package pl.bartchez.jeepclusternavbridge

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.bartchez.jeepclusternavbridge.bridge.ClusterNavigationDispatcher
import pl.bartchez.jeepclusternavbridge.bridge.DiagnosticLogger
import pl.bartchez.jeepclusternavbridge.bridge.LogUploader
import pl.bartchez.jeepclusternavbridge.bridge.NavBridgeBus
import pl.bartchez.jeepclusternavbridge.bridge.UconnectSystemScanner
import pl.bartchez.jeepclusternavbridge.databinding.ActivityMainBinding
import pl.bartchez.jeepclusternavbridge.updater.GitHubUpdater

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val GMAPS_ANDROID_81_URL =
            "https://www.apkmirror.com/apk/google-inc/maps/maps-11-118-0102-release/"
        private const val GMAPS_ALL_RELEASES_URL =
            "https://www.apkmirror.com/apk/google-inc/maps/"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var dispatcher: ClusterNavigationDispatcher
    private lateinit var updater: GitHubUpdater

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dispatcher = ClusterNavigationDispatcher.getInstance(applicationContext)
        updater = GitHubUpdater(applicationContext)

        setupUi()
        observeFlows()

        DiagnosticLogger.info(
            TAG,
            "Uruchomiono JeepClusterNavBridge v${BuildConfig.VERSION_NAME} " +
                "(SDK=${Build.VERSION.SDK_INT}, ABI=${Build.SUPPORTED_ABIS.joinToString()})"
        )

        // Background non-blocking GitHub update check and root check on startup
        checkGithubUpdates(silentIfUpToDate = true)
        checkRootInBackground()
    }

    private fun checkRootInBackground() {
        lifecycleScope.launch {
            val rootResult = withContext(Dispatchers.IO) {
                UconnectSystemScanner.checkRootStatus(applicationContext)
            }
            if (rootResult.hasRootAccess) {
                binding.tvRootStatus.text = "✓ ROOT (su): TAK (${rootResult.suCommandOutput})"
                binding.tvRootStatus.setBackgroundResource(R.drawable.bg_status_ok)
            } else {
                binding.tvRootStatus.text = "✗ ROOT (su): ${rootResult.summary()}"
                binding.tvRootStatus.setBackgroundResource(R.drawable.bg_status_warn)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatuses()
    }

    private fun setupUi() {
        // Test button
        binding.btnTestCluster.setOnClickListener {
            dispatcher.dispatchTestManeuver()
            Toast.makeText(this, "Wysłano testową strzałkę (200 m w prawo)", Toast.LENGTH_SHORT).show()
        }

        // Scan Uconnect 5 APIs + upload full diagnostic report
        binding.btnUploadLogs.setOnClickListener {
            scanAndUploadLogs()
        }

        // Permission settings buttons
        binding.btnOpenNotifSettings.setOnClickListener {
            openNotificationListenerSettings()
        }
        binding.btnOpenInstallSettings.setOnClickListener {
            openInstallUnknownAppsSettings()
        }

        // Method switches (A, B, C)
        binding.switchMethodA.isChecked = dispatcher.methodAEnabled
        binding.switchMethodB.isChecked = dispatcher.methodBEnabled
        binding.switchMethodC.isChecked = dispatcher.methodCEnabled

        binding.switchMethodA.setOnCheckedChangeListener { _, isChecked ->
            dispatcher.methodAEnabled = isChecked
        }
        binding.switchMethodB.setOnCheckedChangeListener { _, isChecked ->
            dispatcher.methodBEnabled = isChecked
        }
        binding.switchMethodC.setOnCheckedChangeListener { _, isChecked ->
            dispatcher.methodCEnabled = isChecked
        }

        // Google Maps APKMirror buttons
        binding.btnDownloadGmaps81.setOnClickListener {
            openUrl(GMAPS_ANDROID_81_URL, "Google Maps Android 8.1 (APKMirror)")
        }
        binding.btnDownloadGmapsAll.setOnClickListener {
            openUrl(GMAPS_ALL_RELEASES_URL, "Lista wydań Google Maps (APKMirror)")
        }

        // GitHub Updater section
        binding.tvAppVersion.text =
            "Aktualna wersja: v${BuildConfig.VERSION_NAME}  •  Repo: ${GitHubUpdater.DEFAULT_GITHUB_OWNER}/${GitHubUpdater.DEFAULT_GITHUB_REPO}"
        binding.btnCheckGithubUpdate.setOnClickListener {
            checkGithubUpdates(silentIfUpToDate = false)
        }

        // Clear logs button
        binding.btnClearLogs.setOnClickListener {
            DiagnosticLogger.clear()
        }
    }

    private fun observeFlows() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    NavBridgeBus.latestInstruction.collect { instruction ->
                        if (instruction == null) {
                            binding.tvPreviewDistance.text = getString(R.string.preview_waiting_distance)
                            binding.tvPreviewStreet.text = getString(R.string.preview_waiting_street)
                            binding.tvPreviewPackage.text = getString(R.string.preview_waiting_pkg)
                            binding.ivManeuverIcon.setImageResource(R.drawable.ic_nav_arrow_right)
                        } else {
                            binding.tvPreviewDistance.text = instruction.distanceText
                            binding.tvPreviewStreet.text =
                                "${instruction.direction.displayNamePl} • ${instruction.streetName}"
                            binding.tvPreviewPackage.text = "Źródło: ${instruction.sourcePackage}"
                            if (instruction.iconBitmap != null) {
                                binding.ivManeuverIcon.setImageBitmap(instruction.iconBitmap)
                            } else {
                                binding.ivManeuverIcon.setImageResource(instruction.direction.fallbackIconRes)
                            }
                        }
                    }
                }

                launch {
                    NavBridgeBus.listenerConnected.collect {
                        refreshPermissionStatuses()
                    }
                }

                launch {
                    DiagnosticLogger.logs.collect { logText ->
                        binding.tvDiagnosticConsole.text = logText
                    }
                }
            }
        }
    }

    private fun refreshPermissionStatuses() {
        val notifGranted = isNotificationListenerEnabled()
        val listenerConnected = NavBridgeBus.listenerConnected.value

        if (notifGranted) {
            val stateLabel = if (listenerConnected) "AKTYWNY (połączony)" else "PRZYZNANO (oczekuje na system)"
            binding.tvNotifPermissionStatus.text = "✓ Dostęp do powiadomień: $stateLabel"
            binding.tvNotifPermissionStatus.setBackgroundResource(R.drawable.bg_status_ok)
        } else {
            binding.tvNotifPermissionStatus.text = "✗ Dostęp do powiadomień (NotificationListener): BRAK"
            binding.tvNotifPermissionStatus.setBackgroundResource(R.drawable.bg_status_warn)
        }

        val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            packageManager.canRequestPackageInstalls()
        } else {
            true
        }

        if (canInstall) {
            binding.tvInstallPermissionStatus.text = "✓ Instalacja pakietów APK (REQUEST_INSTALL_PACKAGES): PRZYZNANO"
            binding.tvInstallPermissionStatus.setBackgroundResource(R.drawable.bg_status_ok)
        } else {
            binding.tvInstallPermissionStatus.text = "✗ Instalacja pakietów APK (nieznane źródła): BRAK"
            binding.tvInstallPermissionStatus.setBackgroundResource(R.drawable.bg_status_warn)
        }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?: return false
        return enabled.contains(packageName)
    }

    private fun openNotificationListenerSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Nie udało się otworzyć ustawień NotificationListener", t)
            Toast.makeText(this, "Nie można otworzyć ustawień powiadomień.", Toast.LENGTH_LONG).show()
        }
    }

    private fun openInstallUnknownAppsSettings() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Nie udało się otworzyć ustawień instalacji APK", t)
            Toast.makeText(this, "Nie można otworzyć ustawień instalacji APK.", Toast.LENGTH_LONG).show()
        }
    }

    private fun scanAndUploadLogs() {
        binding.btnUploadLogs.isEnabled = false
        binding.btnUploadLogs.text = "SKANOWANIE I WYSYŁANIE LOGÓW..."
        binding.tvUploadResult.visibility = View.GONE

        lifecycleScope.launch {
            // Run a fresh test maneuver so its exact logs are always included
            dispatcher.dispatchTestManeuver()

            val report = withContext(Dispatchers.Default) {
                UconnectSystemScanner.buildFullReport(applicationContext)
            }
            val result = LogUploader.uploadReport(report)

            binding.btnUploadLogs.isEnabled = true
            binding.btnUploadLogs.text = getString(R.string.btn_upload_logs)

            result.onSuccess { url ->
                val shortDisplay = url.removePrefix("https://").removePrefix("http://")
                binding.tvUploadResult.visibility = View.VISIBLE
                binding.tvUploadResult.setBackgroundResource(R.drawable.bg_status_ok)
                binding.tvUploadResult.text = "PODAJ TEN KOD:\n$shortDisplay"
                Toast.makeText(this@MainActivity, "Wysłano logi: $shortDisplay", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                binding.tvUploadResult.visibility = View.VISIBLE
                binding.tvUploadResult.setBackgroundResource(R.drawable.bg_status_warn)
                binding.tvUploadResult.text = "Błąd wysyłania:\n${err.message}"
            }
        }
    }

    private fun openUrl(url: String, label: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
            DiagnosticLogger.info(TAG, "Otwarto w przeglądarce: $label -> $url")
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Brak przeglądarki do otwarcia $url", t)
            Toast.makeText(this, "Brak przeglądarki WWW na urządzeniu.", Toast.LENGTH_LONG).show()
        }
    }

    private fun checkGithubUpdates(silentIfUpToDate: Boolean) {
        binding.btnCheckGithubUpdate.isEnabled = false
        lifecycleScope.launch {
            val result = updater.checkForUpdate()
            binding.btnCheckGithubUpdate.isEnabled = true

            when (result) {
                is GitHubUpdater.UpdateCheckResult.UpdateAvailable -> {
                    showUpdateDialog(result.release)
                }

                is GitHubUpdater.UpdateCheckResult.UpToDate -> {
                    if (!silentIfUpToDate) {
                        Toast.makeText(
                            this@MainActivity,
                            "Masz najnowszą wersję (v${result.currentVersion}).",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                is GitHubUpdater.UpdateCheckResult.NoApkAsset -> {
                    if (!silentIfUpToDate) {
                        Toast.makeText(
                            this@MainActivity,
                            "Wydanie ${result.latestTag} nie zawiera pliku .apk.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                is GitHubUpdater.UpdateCheckResult.Error -> {
                    if (!silentIfUpToDate) {
                        Toast.makeText(
                            this@MainActivity,
                            "Błąd sprawdzania aktualizacji: ${result.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(release: GitHubUpdater.ReleaseInfo) {
        AlertDialog.Builder(this)
            .setTitle("Dostępna aktualizacja ${release.tagName}")
            .setMessage("Plik: ${release.apkFileName}\n\nZmiany:\n${release.changelog}")
            .setPositiveButton("Pobierz i zainstaluj") { _, _ ->
                downloadAndInstallApk(release)
            }
            .setNegativeButton("Później", null)
            .show()
    }

    private fun downloadAndInstallApk(release: GitHubUpdater.ReleaseInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                this,
                "Najpierw przyznaj uprawnienie instalacji z nieznanych źródeł.",
                Toast.LENGTH_LONG
            ).show()
            openInstallUnknownAppsSettings()
            return
        }

        binding.btnCheckGithubUpdate.isEnabled = false
        binding.btnCheckGithubUpdate.text = "POBIERANIE APK (0%)..."

        lifecycleScope.launch {
            val downloadResult = updater.downloadApk(release) { percent ->
                binding.btnCheckGithubUpdate.text = "POBIERANIE APK ($percent%)..."
            }

            binding.btnCheckGithubUpdate.isEnabled = true
            binding.btnCheckGithubUpdate.text = getString(R.string.btn_check_github_update)

            downloadResult.onSuccess { apkFile ->
                try {
                    updater.launchApkInstaller(apkFile)
                } catch (t: Throwable) {
                    Toast.makeText(
                        this@MainActivity,
                        "Błąd uruchamiania instalatora: ${t.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Błąd pobierania APK: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
