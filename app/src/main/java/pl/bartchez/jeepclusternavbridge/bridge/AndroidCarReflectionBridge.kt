package pl.bartchez.jeepclusternavbridge.bridge

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Bundle
import android.os.IBinder
import pl.bartchez.jeepclusternavbridge.model.ManeuverDirection
import pl.bartchez.jeepclusternavbridge.model.NavInstruction
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Safe runtime reflection bridge for Android 8.1 AAOS (Harman Uconnect 5 / fca_dv2).
 * Implements the exact CarAppFocusManager & CarNavigationStatusManager APIs found on Uconnect 5:
 *  - requestAppFocus(APP_FOCUS_TYPE_NAVIGATION, callback)
 *  - sendNavigationStatus(STATUS_ACTIVE / STATUS_INACTIVE)
 *  - sendNavigationTurnEvent(event, eventName, turnAngle, turnNumber, image, turnSide)
 *  - sendNavigationTurnDistanceEvent(distanceMeters, timeSeconds, displayDistanceMillis, unit)
 */
class AndroidCarReflectionBridge(private val context: Context) {

    companion object {
        private const val TAG = "CarReflect"
        private const val APP_FOCUS_SERVICE = "app_focus"
        private const val CAR_NAVIGATION_SERVICE = "car_navigation_service"
        private const val APP_FOCUS_TYPE_NAVIGATION = 1

        // CarNavigationStatusManager constants from Uconnect 5 (Android 8.1)
        private const val STATUS_ACTIVE = 1
        private const val STATUS_INACTIVE = 2

        private const val DISTANCE_METERS = 1
        private const val DISTANCE_KILOMETERS = 2

        private const val TURN_UNKNOWN = 0
        private const val TURN_SLIGHT_TURN = 3
        private const val TURN_TURN = 4
        private const val TURN_SHARP_TURN = 5
        private const val TURN_U_TURN = 6
        private const val TURN_ROUNDABOUT_ENTER_AND_EXIT = 13
        private const val TURN_STRAIGHT = 14
        private const val TURN_DESTINATION = 19

        private const val TURN_SIDE_LEFT = 1
        private const val TURN_SIDE_RIGHT = 2
        private const val TURN_SIDE_UNSPECIFIED = 3
    }

    private var carInstance: Any? = null
    private var appFocusManager: Any? = null
    private var navStatusManager: Any? = null
    private var ownershipCallbackProxy: Any? = null

    @Volatile
    private var isConnecting = false

    @Volatile
    private var isCarConnected = false

    @Volatile
    private var navStatusActive = false

    private fun unwrap(t: Throwable): Throwable {
        return if (t is InvocationTargetException && t.targetException != null) {
            t.targetException
        } else {
            t
        }
    }

    fun ensureConnected(): Boolean {
        if (carInstance != null && isCarConnected) {
            if (appFocusManager == null || navStatusManager == null) {
                initManagers()
            }
            return true
        }
        if (isConnecting) return false

        return try {
            val carClass = Class.forName("android.car.Car")

            // Android 8.1 (API 27) AAOS: Car.createCar(Context, ServiceConnection) + connect()
            val legacyCreate = carClass.getMethod(
                "createCar",
                Context::class.java,
                ServiceConnection::class.java
            )
            isConnecting = true
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    isConnecting = false
                    isCarConnected = true
                    DiagnosticLogger.info(TAG, "android.car.Car ServiceConnection połączony ($name).")
                    initManagers()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    isConnecting = false
                    isCarConnected = false
                    navStatusActive = false
                    appFocusManager = null
                    navStatusManager = null
                    DiagnosticLogger.warn(TAG, "android.car.Car ServiceConnection rozłączony.")
                }
            }

            val created = legacyCreate.invoke(null, context.applicationContext, connection)
            carInstance = created
            if (created != null) {
                val connectMethod = carClass.getMethod("connect")
                connectMethod.invoke(created)
                DiagnosticLogger.info(TAG, "Wywołano android.car.Car.connect() (Android 8.1 API 27).")
                true
            } else {
                isConnecting = false
                DiagnosticLogger.warn(TAG, "Car.createCar() zwróciło null.")
                false
            }
        } catch (t: Throwable) {
            isConnecting = false
            DiagnosticLogger.error(TAG, "Błąd inicjalizacji android.car.Car", unwrap(t))
            false
        }
    }

    private fun initManagers() {
        val car = carInstance ?: return
        val getCarManager = try {
            car.javaClass.getMethod("getCarManager", String::class.java)
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Brak metody getCarManager", unwrap(t))
            return
        }

        try {
            appFocusManager = getCarManager.invoke(car, APP_FOCUS_SERVICE)
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "getCarManager(app_focus) błąd", unwrap(t))
        }

        try {
            navStatusManager = getCarManager.invoke(car, CAR_NAVIGATION_SERVICE)
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "getCarManager(car_navigation_service) błąd", unwrap(t))
        }

        DiagnosticLogger.info(
            TAG,
            "Managery AAOS: CarAppFocusManager=${appFocusManager != null}, " +
                "CarNavigationStatusManager=${navStatusManager != null}"
        )

        navStatusManager?.let { mgr ->
            try {
                val infoMethod = mgr.javaClass.getMethod("getInstrumentClusterInfo")
                val clusterInfo = infoMethod.invoke(mgr)
                DiagnosticLogger.info(TAG, "InstrumentClusterInfo: $clusterInfo")
            } catch (t: Throwable) {
                DiagnosticLogger.error(TAG, "getInstrumentClusterInfo() błąd", unwrap(t))
            }
        }
    }

    /**
     * Requests APP_FOCUS_TYPE_NAVIGATION from CarAppFocusManager.
     * Proxy properly implements hashCode/equals/toString so HashMap storage inside AOSP does not throw NPE.
     */
    fun requestNavigationFocus(): Boolean {
        if (!ensureConnected()) return false
        val manager = appFocusManager ?: run {
            DiagnosticLogger.warn(TAG, "CarAppFocusManager jeszcze niegotowy (poczekaj sekundę po starcie i kliknij ponownie).")
            return false
        }

        return try {
            val callbackClass = Class.forName(
                "android.car.CarAppFocusManager\$OnAppFocusOwnershipCallback"
            )
            if (ownershipCallbackProxy == null) {
                ownershipCallbackProxy = Proxy.newProxyInstance(
                    callbackClass.classLoader,
                    arrayOf(callbackClass)
                ) { proxy, method, args ->
                    when (method.name) {
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.firstOrNull()
                        "toString" -> "JeepClusterNavOwnershipCallback"
                        "onAppFocusOwnershipGranted" -> {
                            DiagnosticLogger.info(TAG, "CarAppFocusManager: PRZYZNANO APP_FOCUS_TYPE_NAVIGATION!")
                            null
                        }
                        "onAppFocusOwnershipLost" -> {
                            navStatusActive = false
                            DiagnosticLogger.warn(TAG, "CarAppFocusManager: UTRACONO APP_FOCUS_TYPE_NAVIGATION.")
                            null
                        }
                        else -> null
                    }
                }
            }

            val requestMethod = manager.javaClass.getMethod(
                "requestAppFocus",
                Int::class.javaPrimitiveType,
                callbackClass
            )
            val result = requestMethod.invoke(
                manager,
                APP_FOCUS_TYPE_NAVIGATION,
                ownershipCallbackProxy
            ) as? Int ?: -1

            DiagnosticLogger.info(
                TAG,
                "CarAppFocusManager.requestAppFocus(NAVIGATION) -> wynik=$result (1=SUCCEEDED, 0=FAILED)"
            )
            result == 1
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Błąd wywołania requestAppFocus", unwrap(t))
            false
        }
    }

    fun abandonNavigationFocus() {
        val navMgr = navStatusManager
        if (navMgr != null && navStatusActive) {
            try {
                val statusMethod = navMgr.javaClass.getMethod("sendNavigationStatus", Int::class.javaPrimitiveType)
                statusMethod.invoke(navMgr, STATUS_INACTIVE)
                navStatusActive = false
                DiagnosticLogger.info(TAG, "CarNavigationStatusManager.sendNavigationStatus(INACTIVE) OK.")
            } catch (t: Throwable) {
                DiagnosticLogger.error(TAG, "sendNavigationStatus(INACTIVE) błąd", unwrap(t))
            }
        }

        val manager = appFocusManager ?: return
        val callback = ownershipCallbackProxy ?: return
        try {
            val callbackClass = Class.forName(
                "android.car.CarAppFocusManager\$OnAppFocusOwnershipCallback"
            )
            val abandonMethod = manager.javaClass.getMethod(
                "abandonAppFocus",
                callbackClass,
                Int::class.javaPrimitiveType
            )
            abandonMethod.invoke(manager, callback, APP_FOCUS_TYPE_NAVIGATION)
            DiagnosticLogger.info(TAG, "CarAppFocusManager.abandonAppFocus(NAVIGATION) OK.")
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "abandonAppFocus pominięte: ${unwrap(t).message}")
        }
    }

    /**
     * Dispatches Turn-by-Turn maneuver via Android 8.1 Harman Uconnect 5 CarNavigationStatusManager:
     * 1) sendNavigationStatus(STATUS_ACTIVE)
     * 2) sendNavigationTurnEvent(event, eventName, turnAngle, turnNumber, image, turnSide)
     * 3) sendNavigationTurnDistanceEvent(distanceMeters, timeSeconds, displayDistanceMillis, unit)
     */
    fun sendLegacyClusterEvent(instruction: NavInstruction) {
        val manager = navStatusManager ?: run {
            DiagnosticLogger.warn(TAG, "CarNavigationStatusManager niedostępny (null).")
            return
        }

        // 1. Activate navigation status on cluster
        try {
            if (!navStatusActive) {
                val statusMethod = manager.javaClass.getMethod(
                    "sendNavigationStatus",
                    Int::class.javaPrimitiveType
                )
                statusMethod.invoke(manager, STATUS_ACTIVE)
                navStatusActive = true
                DiagnosticLogger.info(TAG, "sendNavigationStatus(STATUS_ACTIVE=1) OK!")
            }
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "sendNavigationStatus(ACTIVE) błąd", unwrap(t))
        }

        // 2. Send Turn Event (icon + direction + street name)
        val (turnEvent, turnSide, turnAngle) = mapDirectionToOreoTurn(instruction.direction)
        val streetName: CharSequence = instruction.streetName.ifBlank { instruction.direction.displayNamePl }
        val scaledBitmap = instruction.iconBitmap?.let { bmp ->
            runCatching { Bitmap.createScaledBitmap(bmp, 128, 128, true) }.getOrNull() ?: bmp
        }

        try {
            val turnMethod = manager.javaClass.getMethod(
                "sendNavigationTurnEvent",
                Int::class.javaPrimitiveType,
                CharSequence::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Bitmap::class.java,
                Int::class.javaPrimitiveType
            )
            turnMethod.invoke(
                manager,
                turnEvent,
                streetName,
                turnAngle,
                0,
                scaledBitmap,
                turnSide
            )
            DiagnosticLogger.info(
                TAG,
                "sendNavigationTurnEvent(event=$turnEvent, street='$streetName', angle=$turnAngle, side=$turnSide, bmp=${scaledBitmap != null}) OK!"
            )
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "sendNavigationTurnEvent błąd", unwrap(t))
        }

        // 3. Send Turn Distance Event (distance countdown)
        val metersInt = instruction.distanceMeters.toInt().coerceAtLeast(1)
        val (displayDistMillis, unit) = if (metersInt >= 1000) {
            metersInt to DISTANCE_KILOMETERS
        } else {
            (metersInt * 1000) to DISTANCE_METERS
        }
        val estSeconds = (metersInt / 10).coerceAtLeast(5)

        try {
            val distMethod = manager.javaClass.getMethod(
                "sendNavigationTurnDistanceEvent",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            distMethod.invoke(
                manager,
                metersInt,
                estSeconds,
                displayDistMillis,
                unit
            )
            DiagnosticLogger.info(
                TAG,
                "sendNavigationTurnDistanceEvent(meters=$metersInt, sec=$estSeconds, displayMillis=$displayDistMillis, unit=$unit) OK!"
            )
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "sendNavigationTurnDistanceEvent błąd", unwrap(t))
        }
    }

    private fun mapDirectionToOreoTurn(direction: ManeuverDirection): Triple<Int, Int, Int> {
        return when (direction) {
            ManeuverDirection.TURN_RIGHT -> Triple(TURN_TURN, TURN_SIDE_RIGHT, 90)
            ManeuverDirection.TURN_LEFT -> Triple(TURN_TURN, TURN_SIDE_LEFT, 90)
            ManeuverDirection.TURN_SLIGHT_RIGHT -> Triple(TURN_SLIGHT_TURN, TURN_SIDE_RIGHT, 45)
            ManeuverDirection.TURN_SLIGHT_LEFT -> Triple(TURN_SLIGHT_TURN, TURN_SIDE_LEFT, 45)
            ManeuverDirection.TURN_SHARP_RIGHT -> Triple(TURN_SHARP_TURN, TURN_SIDE_RIGHT, 135)
            ManeuverDirection.TURN_SHARP_LEFT -> Triple(TURN_SHARP_TURN, TURN_SIDE_LEFT, 135)
            ManeuverDirection.U_TURN -> Triple(TURN_U_TURN, TURN_SIDE_LEFT, 180)
            ManeuverDirection.ROUNDABOUT -> Triple(TURN_ROUNDABOUT_ENTER_AND_EXIT, TURN_SIDE_RIGHT, 90)
            ManeuverDirection.STRAIGHT -> Triple(TURN_STRAIGHT, TURN_SIDE_UNSPECIFIED, 0)
            ManeuverDirection.DESTINATION -> Triple(TURN_DESTINATION, TURN_SIDE_UNSPECIFIED, 0)
            ManeuverDirection.UNKNOWN -> Triple(TURN_UNKNOWN, TURN_SIDE_UNSPECIFIED, 0)
        }
    }
}
