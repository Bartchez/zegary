package pl.bartchez.jeepclusternavbridge.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Uploads diagnostic logs with one tap (no login / no API token required)
 * and returns a short public URL (e.g., https://paste.rs/xxxxx) that can be read out loud.
 */
object LogUploader {

    private const val TAG = "LogUploader"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun uploadReport(reportText: String): Result<String> = withContext(Dispatchers.IO) {
        // Provider 1: paste.rs (returns ultra-short URL like https://paste.rs/abc12)
        val pasteRs = tryPasteRs(reportText)
        if (pasteRs.isSuccess) return@withContext pasteRs

        // Provider 2: dpaste.org (fallback)
        val dpaste = tryDpasteOrg(reportText)
        if (dpaste.isSuccess) return@withContext dpaste

        Result.failure(
            IllegalStateException(
                "Nie udało się wysłać logów. paste.rs: ${pasteRs.exceptionOrNull()?.message}; " +
                    "dpaste.org: ${dpaste.exceptionOrNull()?.message}"
            )
        )
    }

    private fun tryPasteRs(content: String): Result<String> {
        return try {
            val body = content.toRequestBody("text/plain; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url("https://paste.rs/")
                .header("User-Agent", "JeepClusterNavBridge")
                .post(body)
                .build()

            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string()?.trim().orEmpty()
                if (resp.isSuccessful && text.startsWith("http")) {
                    DiagnosticLogger.info(TAG, "Wysłano logi -> $text")
                    Result.success(text)
                } else {
                    Result.failure(IllegalStateException("HTTP ${resp.code}: $text"))
                }
            }
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "paste.rs błąd: ${t.message}")
            Result.failure(t)
        }
    }

    private fun tryDpasteOrg(content: String): Result<String> {
        return try {
            val body = FormBody.Builder()
                .add("content", content)
                .add("syntax", "text")
                .add("expiry_days", "7")
                .build()
            val request = Request.Builder()
                .url("https://dpaste.org/api/")
                .header("User-Agent", "JeepClusterNavBridge")
                .post(body)
                .build()

            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string()?.trim()?.trim('"').orEmpty()
                if (resp.isSuccessful && text.startsWith("http")) {
                    DiagnosticLogger.info(TAG, "Wysłano logi (dpaste) -> $text")
                    Result.success(text)
                } else {
                    Result.failure(IllegalStateException("HTTP ${resp.code}: $text"))
                }
            }
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "dpaste.org błąd: ${t.message}")
            Result.failure(t)
        }
    }
}
