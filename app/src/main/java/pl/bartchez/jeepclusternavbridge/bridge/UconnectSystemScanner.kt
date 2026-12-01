package pl.bartchez.jeepclusternavbridge.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import pl.bartchez.jeepclusternavbridge.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Inspects the Uconnect 5 / Android 8.1 AAOS runtime environment via safe reflection
 * and PackageManager queries to discover exact cluster navigation APIs and OEM services.
 */
object UconnectSystemScanner {

    data class RootCheckResult(
        val hasRootAccess: Boolean,
        val suBinariesFound: List<String>,
        val rootAppsFound: List<String>,
        val suCommandOutput: String
    ) {
        fun summary(): String = when {
            hasRootAccess -> "ROOT DOSTĘPNY ($suCommandOutput)"
            suBinariesFound.isNotEmpty() || rootAppsFound.isNotEmpty() ->
                "Wykryto ślady root (${(suBinariesFound + rootAppsFound).joinToString()}), ale brak dostępu su: $suCommandOutput"
            else -> "BRAK ROOTA (brak binarki su i aplikacji Magisk/SuperSU)"
        }
    }

    fun checkRootStatus(context: Context): RootCheckResult {
        val suPaths = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su"
        )
        val foundBins = suPaths.filter { runCatching { File(it).exists() }.getOrDefault(false) }

        val rootPkgs = listOf(
            "com.topjohnwu.magisk",
            "eu.chainfire.supersu",
            "me.weishu.kernelsu",
            "com.noshufou.android.su",
            "com.koushikdutta.superuser"
        )
        val foundApps = rootPkgs.filter { pkg ->
            runCatching {
                context.packageManager.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
        }

        var hasRoot = false
        val cmdOut = try {
            val proc = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                "timeout (oczekiwanie na potwierdzenie su)"
            } else {
                val out = proc.inputStream.bufferedReader().readText().trim()
                if (out.contains("uid=0")) {
                    hasRoot = true
                }
                out.ifBlank { "exit=${proc.exitValue()}" }
            }
        } catch (t: Throwable) {
            "${t.javaClass.simpleName}: ${t.message}"
        }

        val result = RootCheckResult(
            hasRootAccess = hasRoot,
            suBinariesFound = foundBins,
            rootAppsFound = foundApps,
            suCommandOutput = cmdOut
        )
        DiagnosticLogger.info(TAG, "RootCheck: ${result.summary()}")
        return result
    }

    private const val TAG = "UconnectScan"

    private val RELEVANT_KEYWORDS = listOf(
        "car", "cluster", "ipc", "uconnect", "harman", "fca", "stellantis",
        "jeep", "tomtom", "nav", "maps", "yanosik", "auto", "projection", "hud", "tbt"
    )

    fun buildFullReport(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("========================================")
        sb.appendLine("JeepClusterNavBridge DIAGNOSTIC REPORT")
        sb.appendLine("========================================")
        sb.appendLine("AppVersion: ${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK=${Build.VERSION.SDK_INT})")
        sb.appendLine("Device: ${Build.MANUFACTURER} / ${Build.BRAND} / ${Build.MODEL} / ${Build.PRODUCT}")
        sb.appendLine("Fingerprint: ${Build.FINGERPRINT}")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
        sb.appendLine("FEATURE_AUTOMOTIVE: ${context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)}")
        val rootCheck = checkRootStatus(context)
        sb.appendLine("ROOT: ${rootCheck.summary()}")
        sb.appendLine("ROOT_BINS: ${rootCheck.suBinariesFound}")
        sb.appendLine("ROOT_APPS: ${rootCheck.rootAppsFound}")
        sb.appendLine("ROOT_SU_ID: ${rootCheck.suCommandOutput}")
        sb.appendLine()

        // 1. Inspect android.car.* classes & methods
        sb.appendLine("--- ANDROID.CAR REFLECTION ---")
        inspectClass(sb, "android.car.Car")
        inspectClass(sb, "android.car.CarAppFocusManager")
        inspectClass(sb, "android.car.navigation.CarNavigationStatusManager")
        inspectClass(sb, "android.car.navigation.CarNavigationInstrumentCluster")
        inspectClass(sb, "android.car.cluster.CarInstrumentClusterManager")
        inspectClass(sb, "android.car.cluster.navigation.NavigationState")
        inspectClass(sb, "android.car.cluster.renderer.InstrumentClusterRenderer")
        inspectClass(sb, "android.car.cluster.renderer.InstrumentClusterRenderingService")
        inspectClass(sb, "android.car.cluster.renderer.NavigationRenderer")
        sb.appendLine()

        // 2. Inspect installed automotive / cluster / Uconnect packages
        sb.appendLine("--- INSTALLED AUTOMOTIVE / UCONNECT PACKAGES ---")
        try {
            val packages = context.packageManager.getInstalledPackages(0)
                .map { "${it.packageName} (v=${it.versionName})" }
                .filter { pkg ->
                    val lower = pkg.lowercase()
                    RELEVANT_KEYWORDS.any { lower.contains(it) }
                }
                .sorted()

            if (packages.isEmpty()) {
                sb.appendLine("(none matched)")
            } else {
                packages.forEach { sb.appendLine("  $it") }
            }
        } catch (t: Throwable) {
            sb.appendLine("Error listing packages: ${t.javaClass.simpleName}: ${t.message}")
        }
        sb.appendLine()

        // 3. Query CarApp / Navigation / Cluster services
        sb.appendLine("--- MATCHING SERVICES (INTENT QUERY) ---")
        val serviceActions = listOf(
            "androidx.car.app.CarAppService",
            "android.car.cluster.INSTRUMENT_CLUSTER_RENDERER",
            "android.car.ICar",
            "com.google.android.gms.car.CAR_SERVICE"
        )
        for (action in serviceActions) {
            try {
                val resolved = context.packageManager.queryIntentServices(Intent(action), 0)
                sb.appendLine("Action '$action': ${resolved.size} match(es)")
                resolved.forEach { ri ->
                    sb.appendLine("  -> ${ri.serviceInfo?.packageName}/${ri.serviceInfo?.name}")
                }
            } catch (t: Throwable) {
                sb.appendLine("Action '$action' query error: ${t.message}")
            }
        }
        sb.appendLine()

        // 4. Current live diagnostic console logs
        sb.appendLine("--- LIVE CONSOLE LOGS ---")
        sb.appendLine(DiagnosticLogger.logs.value)
        sb.appendLine("========================================")

        DiagnosticLogger.info(TAG, "Wygenerowano raport diagnostyczny (${sb.length} znaków).")
        return sb.toString()
    }

    private fun inspectClass(sb: StringBuilder, className: String) {
        try {
            val clazz = Class.forName(className)
            sb.appendLine("[FOUND] $className")

            // String/Int constants
            val constants = clazz.fields
                .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) }
                .take(40)
            if (constants.isNotEmpty()) {
                sb.appendLine("  Fields:")
                for (f in constants) {
                    val v = runCatching { f.get(null) }.getOrNull()
                    sb.appendLine("    ${f.name} = $v")
                }
            }

            // Declared public methods
            val methods = clazz.declaredMethods
                .filter { java.lang.reflect.Modifier.isPublic(it.modifiers) }
                .sortedBy { it.name }
            sb.appendLine("  Public Methods (${methods.size}):")
            for (m in methods) {
                val params = m.parameterTypes.joinToString(", ") { it.simpleName }
                sb.appendLine("    ${m.name}($params): ${m.returnType.simpleName}")
            }
        } catch (e: ClassNotFoundException) {
            sb.appendLine("[MISSING] $className")
        } catch (t: Throwable) {
            sb.appendLine("[ERROR] $className -> ${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
