package pl.bartchez.jeepclusternavbridge.bridge

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLogger {
    private const val TAG = "JeepClusterNavBridge"
    private const val MAX_LINES = 150

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lock = Any()
    private val buffer = ArrayDeque<String>(MAX_LINES)

    private val _logs = MutableStateFlow("Konsola diagnostyczna gotowa (Android 8.1 / Uconnect 5).\n")
    val logs: StateFlow<String> = _logs.asStateFlow()

    fun info(tag: String, message: String) {
        Log.i(TAG, "[$tag] $message")
        append("I", tag, message)
    }

    fun warn(tag: String, message: String) {
        Log.w(TAG, "[$tag] $message")
        append("W", tag, message)
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        Log.e(TAG, "[$tag] $message", throwable)
        val detail = if (throwable != null) {
            "$message -> ${throwable.javaClass.simpleName}: ${throwable.message}"
        } else {
            message
        }
        append("E", tag, detail)
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _logs.value = "Logi wyczyszczone.\n"
        }
    }

    private fun append(level: String, tag: String, message: String) {
        val ts = timeFormat.format(Date())
        val line = "[$ts][$level][$tag] $message"
        synchronized(lock) {
            if (buffer.size >= MAX_LINES) {
                buffer.removeFirst()
            }
            buffer.addLast(line)
            _logs.value = buffer.joinToString("\n")
        }
    }
}
