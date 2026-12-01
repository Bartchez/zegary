package pl.bartchez.jeepclusternavbridge.updater

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import pl.bartchez.jeepclusternavbridge.BuildConfig
import pl.bartchez.jeepclusternavbridge.bridge.DiagnosticLogger
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class GitHubUpdater(
    private val context: Context,
    private val owner: String = DEFAULT_GITHUB_OWNER,
    private val repo: String = DEFAULT_GITHUB_REPO
) {
    companion object {
        // =====================================================================
        // KONFIGURACJA REPOZYTORIUM GITHUB (zmień w razie potrzeby)
        // =====================================================================
        const val DEFAULT_GITHUB_OWNER = "Bartchez"
        const val DEFAULT_GITHUB_REPO = "zegary"
        // =====================================================================

        private const val TAG = "GitHubUpdater"
    }

    data class ReleaseInfo(
        val tagName: String,
        val releaseName: String,
        val changelog: String,
        val apkFileName: String,
        val apkDownloadUrl: String
    )

    sealed class UpdateCheckResult {
        data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult()
        data class UpToDate(val currentVersion: String, val latestTag: String) : UpdateCheckResult()
        data class NoApkAsset(val latestTag: String) : UpdateCheckResult()
        data class Error(val message: String) : UpdateCheckResult()
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val url = "https://api.github.com/repos/$owner/$repo/releases/latest"
        DiagnosticLogger.info(TAG, "Sprawdzanie aktualizacji: $url (obecna: ${BuildConfig.VERSION_NAME})")

        try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "JeepClusterNavBridge/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = "GitHub API HTTP ${response.code} (${response.message})"
                    DiagnosticLogger.warn(TAG, err)
                    return@withContext UpdateCheckResult.Error(err)
                }

                val bodyStr = response.body?.string().orEmpty()
                if (bodyStr.isBlank()) {
                    return@withContext UpdateCheckResult.Error("Pusta odpowiedź z GitHub API.")
                }

                val json = JSONObject(bodyStr)
                val tagName = json.optString("tag_name", "").trim()
                val releaseName = json.optString("name", tagName).ifBlank { tagName }
                val changelog = json.optString("body", "Brak opisu zmian.").ifBlank { "Brak opisu zmian." }

                if (tagName.isBlank()) {
                    return@withContext UpdateCheckResult.Error("Brak pola tag_name w wydaniu GitHub.")
                }

                if (!isRemoteNewer(BuildConfig.VERSION_NAME, tagName)) {
                    DiagnosticLogger.info(TAG, "Aplikacja jest aktualna (lokalna=${BuildConfig.VERSION_NAME}, GitHub=$tagName).")
                    return@withContext UpdateCheckResult.UpToDate(BuildConfig.VERSION_NAME, tagName)
                }

                val assets = json.optJSONArray("assets")
                var apkName: String? = null
                var apkUrl: String? = null

                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        val downloadUrl = asset.optString("browser_download_url", "")
                        if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotBlank()) {
                            apkName = name
                            apkUrl = downloadUrl
                            break
                        }
                    }
                }

                if (apkName == null || apkUrl == null) {
                    DiagnosticLogger.warn(TAG, "Znaleziono wydanie $tagName, ale brak pliku .apk w assets.")
                    return@withContext UpdateCheckResult.NoApkAsset(tagName)
                }

                val info = ReleaseInfo(
                    tagName = tagName,
                    releaseName = releaseName,
                    changelog = changelog,
                    apkFileName = apkName,
                    apkDownloadUrl = apkUrl
                )
                DiagnosticLogger.info(TAG, "Dostępna aktualizacja: $tagName ($apkName)")
                UpdateCheckResult.UpdateAvailable(info)
            }
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Błąd sprawdzania aktualizacji z GitHub", t)
            UpdateCheckResult.Error(t.message ?: "Nieznany błąd sieci")
        }
    }

    suspend fun downloadApk(
        release: ReleaseInfo,
        onProgress: (percent: Int) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: return@withContext Result.failure(IllegalStateException("Brak dostępu do katalogu Downloads."))

            if (!downloadsDir.exists()) {
                downloadsDir.mkdirs()
            }

            val safeName = release.apkFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val targetFile = File(downloadsDir, safeName)
            if (targetFile.exists()) {
                targetFile.delete()
            }

            DiagnosticLogger.info(TAG, "Pobieranie APK: ${release.apkDownloadUrl} -> ${targetFile.absolutePath}")

            val request = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("User-Agent", "JeepClusterNavBridge/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Błąd pobierania APK: HTTP ${response.code}")
                    )
                }

                val body = response.body
                    ?: return@withContext Result.failure(IllegalStateException("Pusta treść pliku APK."))

                val totalBytes = body.contentLength()
                var downloadedBytes = 0L
                var lastReportedPercent = -1

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(8 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read

                            if (totalBytes > 0) {
                                val percent = ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
                                if (percent != lastReportedPercent) {
                                    lastReportedPercent = percent
                                    withContext(Dispatchers.Main) {
                                        onProgress(percent)
                                    }
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }

            DiagnosticLogger.info(TAG, "Pobrano APK (${targetFile.length()} B): ${targetFile.name}")
            Result.success(targetFile)
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Błąd pobierania pliku APK", t)
            Result.failure(t)
        }
    }

    fun launchApkInstaller(apkFile: File) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            DiagnosticLogger.info(TAG, "Uruchomiono instalator APK przez FileProvider: ${apkFile.name}")
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Nie udało się uruchomić instalatora APK", t)
            throw t
        }
    }

    internal fun isRemoteNewer(localVersion: String, remoteTag: String): Boolean {
        val localParts = parseSemVer(localVersion)
        val remoteParts = parseSemVer(remoteTag)
        val maxLen = maxOf(localParts.size, remoteParts.size)
        for (i in 0 until maxLen) {
            val l = localParts.getOrElse(i) { 0 }
            val r = remoteParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun parseSemVer(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val mainPart = cleaned.substringBefore("-")
        return mainPart.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    }
}
