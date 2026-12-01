package pl.bartchez.jeepclusternavbridge.bridge

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import pl.bartchez.jeepclusternavbridge.R
import pl.bartchez.jeepclusternavbridge.model.ManeuverDirection
import pl.bartchez.jeepclusternavbridge.model.NavInstruction
import java.io.ByteArrayOutputStream
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Dispatches Turn-by-Turn maneuvers to Uconnect 5 / Android Automotive via 3 independent methods:
 * - Method A: CarAppFocusManager (AAOS) + Jetpack Car App Library NavigationManager (updateTrip)
 * - Method B: High-importance CATEGORY_NAVIGATION notification with CarAppExtender
 * - Method C: Automotive / Uconnect Broadcast Intents + detailed diagnostic logging
 */
class ClusterNavigationDispatcher private constructor(private val context: Context) {

    companion object {
        private const val TAG = "ClusterDispatch"
        private const val PREFS_NAME = "cluster_bridge_prefs"
        private const val KEY_METHOD_A = "method_a_enabled"
        private const val KEY_METHOD_B = "method_b_enabled"
        private const val KEY_METHOD_C = "method_c_enabled"

        private const val NAV_CHANNEL_ID = "jeep_cluster_tbt_channel"
        private const val NAV_NOTIFICATION_ID = 4205

        const val ACTION_CAR_NAV_STATE = "com.android.car.navigation.ACTION_NAVIGATION_STATE"
        const val ACTION_UCONNECT_TBT = "com.fca.uconnect.ACTION_NAV_TBT_UPDATE"
        const val ACTION_GENERIC_TBT = "android.intent.action.NAVIGATION_TBT_UPDATE"

        @Volatile
        private var instance: ClusterNavigationDispatcher? = null

        fun getInstance(context: Context): ClusterNavigationDispatcher {
            return instance ?: synchronized(this) {
                instance ?: ClusterNavigationDispatcher(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val carReflectionBridge = AndroidCarReflectionBridge(context)

    var methodAEnabled: Boolean
        get() = prefs.getBoolean(KEY_METHOD_A, true)
        set(value) {
            prefs.edit().putBoolean(KEY_METHOD_A, value).apply()
            DiagnosticLogger.info(TAG, "Metoda A (CarApp/NavigationManager): ${if (value) "WŁĄCZONA" else "WYŁĄCZONA"}")
        }

    var methodBEnabled: Boolean
        get() = prefs.getBoolean(KEY_METHOD_B, true)
        set(value) {
            prefs.edit().putBoolean(KEY_METHOD_B, value).apply()
            DiagnosticLogger.info(TAG, "Metoda B (CarAppExtender Notification): ${if (value) "WŁĄCZONA" else "WYŁĄCZONA"}")
        }

    var methodCEnabled: Boolean
        get() = prefs.getBoolean(KEY_METHOD_C, true)
        set(value) {
            prefs.edit().putBoolean(KEY_METHOD_C, value).apply()
            DiagnosticLogger.info(TAG, "Metoda C (Intent/Broadcast Uconnect): ${if (value) "WŁĄCZONA" else "WYŁĄCZONA"}")
        }

    init {
        ensureNotificationChannel()
        carReflectionBridge.ensureConnected()
    }

    fun dispatchTestManeuver() {
        val arrowBitmap = renderDrawableToBitmap(R.drawable.ic_nav_arrow_right)
        val testInstruction = NavInstruction(
            sourcePackage = "${context.packageName} (TEST)",
            distanceText = "200 m",
            distanceMeters = 200.0,
            streetName = "ul. Testowa",
            cueText = "Skręt w prawo za 200 m w ul. Testową",
            subText = "Manewr testowy IPC",
            direction = ManeuverDirection.TURN_RIGHT,
            iconBitmap = arrowBitmap,
            isTest = true
        )
        DiagnosticLogger.info(TAG, "=== START TESTU STRZAŁKI NA ZEGARACH: ${testInstruction.cueText} ===")
        NavBridgeBus.publishInstruction(testInstruction)
        dispatch(testInstruction)
    }

    fun dispatch(instruction: NavInstruction) {
        if (!methodAEnabled && !methodBEnabled && !methodCEnabled) {
            DiagnosticLogger.warn(TAG, "Wszystkie metody (A, B, C) są wyłączone – nic nie wysłano.")
            return
        }

        if (methodAEnabled) {
            dispatchMethodA(instruction)
        }
        if (methodBEnabled) {
            dispatchMethodB(instruction)
        }
        if (methodCEnabled) {
            dispatchMethodC(instruction)
        }
    }

    fun stopNavigation() {
        try {
            ClusterCarAppService.stopNavigationOnHost()
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "stopNavigationOnHost błąd: ${t.message}")
        }
        try {
            carReflectionBridge.abandonNavigationFocus()
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "abandonNavigationFocus błąd: ${t.message}")
        }
        try {
            NotificationManagerCompat.from(context).cancel(NAV_NOTIFICATION_ID)
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "cancel notification błąd: ${t.message}")
        }
    }

    /**
     * Method A: CarAppFocusManager (APP_FOCUS_TYPE_NAVIGATION) + Jetpack NavigationManager.updateTrip(Trip)
     */
    private fun dispatchMethodA(instruction: NavInstruction) {
        DiagnosticLogger.info(TAG, "[Metoda A] Wysyłanie manewru przez CarAppFocusManager + NavigationManager...")

        // 1. Request AAOS APP_FOCUS_TYPE_NAVIGATION via safe reflection
        carReflectionBridge.requestNavigationFocus()

        // 2. Build Jetpack Car App Library Trip (Maneuver, Step, TravelEstimate, Destination)
        try {
            val iconCompat = instruction.iconBitmap?.let { IconCompat.createWithBitmap(it) }
                ?: IconCompat.createWithResource(context, instruction.direction.fallbackIconRes)

            val maneuver = Maneuver.Builder(instruction.direction.carAppManeuverType)
                .setIcon(CarIcon.Builder(iconCompat).build())
                .build()

            val step = Step.Builder(instruction.cueText.ifBlank { instruction.direction.displayNamePl })
                .setManeuver(maneuver)
                .setRoad(instruction.streetName.ifBlank { "Trasa aktywna" })
                .build()

            val distanceObj = buildCarDistance(instruction.distanceMeters)
            val etaMs = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5)
            val arrivalTime = DateTimeWithZone.create(etaMs, TimeZone.getDefault())

            val stepEstimate = TravelEstimate.Builder(distanceObj, arrivalTime)
                .setRemainingTimeSeconds(TimeUnit.MINUTES.toSeconds(1))
                .build()

            val destination = Destination.Builder()
                .setName(instruction.streetName.ifBlank { "Cel nawigacji" })
                .build()

            val trip = Trip.Builder()
                .addStep(step, stepEstimate)
                .addDestination(destination, stepEstimate)
                .setCurrentRoad(instruction.streetName.ifBlank { "Trasa" })
                .build()

            if (ClusterCarAppService.isHostBound()) {
                ClusterCarAppService.updateTripOnHost(trip)
            } else {
                DiagnosticLogger.warn(
                    TAG,
                    "[Metoda A] Obiekt Trip zbudowany poprawnie, ale brak aktywnego hosta CarAppService " +
                        "(na Android 8.1 Uconnect 5 może nie używać Jetpack CarApp Host)."
                )
            }
        } catch (e: SecurityException) {
            DiagnosticLogger.error(TAG, "[Metoda A] SecurityException w NavigationManager", e)
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "[Metoda A] Błąd budowania/wysyłania Trip", t)
        }

        // 3. Also try legacy Android 8.1 AAOS CarNavigationStatusManager
        carReflectionBridge.sendLegacyClusterEvent(instruction)
    }

    /**
     * Method B: High-importance CATEGORY_NAVIGATION notification enriched with CarAppExtender.
     */
    private fun dispatchMethodB(instruction: NavInstruction) {
        DiagnosticLogger.info(TAG, "[Metoda B] Emisja powiadomienia CATEGORY_NAVIGATION + CarAppExtender...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    DiagnosticLogger.warn(TAG, "[Metoda B] Brak uprawnienia POST_NOTIFICATIONS (Android 13+).")
                    return
                }
            }

            ensureNotificationChannel()

            val bitmap = instruction.iconBitmap
                ?: renderDrawableToBitmap(instruction.direction.fallbackIconRes)

            val title = "${instruction.distanceText} • ${instruction.direction.displayNamePl}"
            val text = instruction.streetName.ifBlank { instruction.cueText }

            val carExtender = CarAppExtender.Builder()
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(instruction.direction.fallbackIconRes)
                .setLargeIcon(bitmap)
                .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
                .build()

            val notification = NotificationCompat.Builder(context, NAV_CHANNEL_ID)
                .setSmallIcon(instruction.direction.fallbackIconRes)
                .setLargeIcon(bitmap)
                .setContentTitle(title)
                .setContentText(text)
                .setSubText(instruction.subText.ifBlank { "JeepClusterNavBridge" })
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .extend(carExtender)
                .build()

            NotificationManagerCompat.from(context).notify(NAV_NOTIFICATION_ID, notification)
            DiagnosticLogger.info(TAG, "[Metoda B] Powiadomienie CarAppExtender wysłane (id=$NAV_NOTIFICATION_ID).")
        } catch (e: SecurityException) {
            DiagnosticLogger.error(TAG, "[Metoda B] SecurityException przy emisji powiadomienia", e)
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "[Metoda B] Błąd CarAppExtender", t)
        }
    }

    /**
     * Method C: Broadcast standard Automotive & Uconnect navigation intents with detailed logging.
     */
    private fun dispatchMethodC(instruction: NavInstruction) {
        DiagnosticLogger.info(TAG, "[Metoda C] Wysyłanie broadcastów nawigacyjnych Uconnect / Automotive...")

        val bitmapBytes = instruction.iconBitmap?.let { bmp ->
            runCatching {
                ByteArrayOutputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
                    out.toByteArray()
                }
            }.getOrNull()
        }

        val actions = listOf(
            ACTION_CAR_NAV_STATE,
            ACTION_UCONNECT_TBT,
            ACTION_GENERIC_TBT
        )

        for (action in actions) {
            try {
                val intent = Intent(action).apply {
                    putExtra("source_package", instruction.sourcePackage)
                    putExtra("distance_text", instruction.distanceText)
                    putExtra("distance_meters", instruction.distanceMeters)
                    putExtra("street_name", instruction.streetName)
                    putExtra("cue_text", instruction.cueText)
                    putExtra("maneuver_type", instruction.direction.carAppManeuverType)
                    putExtra("maneuver_name", instruction.direction.name)
                    putExtra("is_test", instruction.isTest)
                    if (bitmapBytes != null) {
                        putExtra("icon_png", bitmapBytes)
                    }
                }
                context.sendBroadcast(intent)
                DiagnosticLogger.info(
                    TAG,
                    "[Metoda C] sendBroadcast($action) OK [dist=${instruction.distanceText}, ul=${instruction.streetName}]"
                )
            } catch (e: SecurityException) {
                DiagnosticLogger.error(TAG, "[Metoda C] SecurityException dla $action", e)
            } catch (t: Throwable) {
                DiagnosticLogger.error(TAG, "[Metoda C] Błąd wysyłania $action", t)
            }
        }
    }

    private fun buildCarDistance(meters: Double): Distance {
        val safeMeters = if (meters > 0.0) meters else 100.0
        return if (safeMeters >= 1000.0) {
            Distance.create(safeMeters / 1000.0, Distance.UNIT_KILOMETERS_P1)
        } else {
            Distance.create(safeMeters, Distance.UNIT_METERS)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(NAV_CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    NAV_CHANNEL_ID,
                    "Wskazówki nawigacji (IPC / Zegary)",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Kanał powiadomień Turn-by-Turn dla wyświetlacza między zegarami Uconnect 5"
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun renderDrawableToBitmap(resId: Int): Bitmap {
        val drawable = ContextCompat.getDrawable(context, resId)
        val width = drawable?.intrinsicWidth?.takeIf { it > 0 } ?: 128
        val height = drawable?.intrinsicHeight?.takeIf { it > 0 } ?: 128
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable?.setBounds(0, 0, width, height)
        drawable?.draw(canvas)
        return bitmap
    }
}
