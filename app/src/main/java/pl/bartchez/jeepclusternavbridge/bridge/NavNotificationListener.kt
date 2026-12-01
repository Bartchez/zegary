package pl.bartchez.jeepclusternavbridge.bridge

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import pl.bartchez.jeepclusternavbridge.model.ManeuverDirection
import pl.bartchez.jeepclusternavbridge.model.NavInstruction

class NavNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "NavListener"
        const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
        const val PKG_YANOSIK = "pl.neptis.yanosik.mobi.android"

        val SUPPORTED_PACKAGES = setOf(
            PKG_GOOGLE_MAPS,
            PKG_YANOSIK
        )

        private val DISTANCE_REGEX = Regex(
            pattern = """(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft)\b""",
            option = RegexOption.IGNORE_CASE
        )
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NavBridgeBus.setListenerConnected(true)
        DiagnosticLogger.info(TAG, "NotificationListenerService połączony z systemem.")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NavBridgeBus.setListenerConnected(false)
        DiagnosticLogger.warn(TAG, "NotificationListenerService rozłączony.")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg !in SUPPORTED_PACKAGES) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        // Ignore empty or non-navigational background status notifications
        if (title.isBlank() && text.isBlank() && bigText.isBlank()) {
            return
        }

        val effectiveText = text.ifBlank { bigText }
        val (distanceText, distanceMeters) = extractDistance(title, effectiveText, subText)
        val streetName = extractStreetName(title, effectiveText, distanceText)
        val cueText = buildCueText(title, effectiveText, streetName)
        val direction = ManeuverDirection.detectFromText(title, effectiveText, subText)
        val bitmap = extractIconBitmap(notification)

        val instruction = NavInstruction(
            sourcePackage = pkg,
            distanceText = distanceText.ifBlank { "--" },
            distanceMeters = distanceMeters,
            streetName = streetName.ifBlank { effectiveText.ifBlank { title } },
            cueText = cueText,
            subText = subText,
            direction = direction,
            iconBitmap = bitmap,
            isTest = false
        )

        DiagnosticLogger.info(
            TAG,
            "Przechwycono [$pkg]: title='$title', text='$effectiveText', sub='$subText', " +
                "dir=${direction.name}, dist=$distanceText (${distanceMeters.toInt()}m), bmp=${bitmap != null}"
        )

        NavBridgeBus.publishInstruction(instruction)
        ClusterNavigationDispatcher.getInstance(applicationContext).dispatch(instruction)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg !in SUPPORTED_PACKAGES) return

        DiagnosticLogger.info(TAG, "Usunięto powiadomienie nawigacyjne z [$pkg] – kończenie sesji TBT.")
        ClusterNavigationDispatcher.getInstance(applicationContext).stopNavigation()
    }

    private fun extractDistance(vararg fields: String): Pair<String, Double> {
        for (field in fields) {
            val match = DISTANCE_REGEX.find(field) ?: continue
            val rawValue = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            val unit = match.groupValues[2].lowercase()
            val meters = when (unit) {
                "km" -> rawValue * 1000.0
                "mi" -> rawValue * 1609.34
                "ft" -> rawValue * 0.3048
                else -> rawValue
            }
            return match.value.trim() to meters
        }
        return "" to 0.0
    }

    private fun extractStreetName(title: String, text: String, distanceText: String): String {
        val cleanedTitle = if (distanceText.isNotBlank()) {
            title.replace(distanceText, "", ignoreCase = true)
                .replace("–", "")
                .replace("-", "")
                .trim()
        } else {
            title
        }
        return when {
            text.isNotBlank() -> text
            cleanedTitle.isNotBlank() -> cleanedTitle
            else -> title
        }
    }

    private fun buildCueText(title: String, text: String, streetName: String): String {
        return when {
            title.isNotBlank() && text.isNotBlank() -> "$title • $text"
            streetName.isNotBlank() -> streetName
            else -> "Nawigacja aktywna"
        }
    }

    @Suppress("DEPRECATION")
    private fun extractIconBitmap(notification: Notification): Bitmap? {
        try {
            notification.getLargeIcon()?.loadDrawable(this)?.let { drawable ->
                return drawableToBitmap(drawable)
            }
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "Nie udało się wczytać LargeIcon(Icon): ${t.message}")
        }

        try {
            val legacyBitmap = notification.extras?.getParcelable<Bitmap>(Notification.EXTRA_LARGE_ICON)
            if (legacyBitmap != null) return legacyBitmap
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "Nie udało się wczytać EXTRA_LARGE_ICON: ${t.message}")
        }

        try {
            notification.smallIcon?.loadDrawable(this)?.let { drawable ->
                return drawableToBitmap(drawable)
            }
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "Nie udało się wczytać SmallIcon: ${t.message}")
        }

        return null
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 96
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 96
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}
