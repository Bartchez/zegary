package pl.bartchez.jeepclusternavbridge.bridge

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import pl.bartchez.jeepclusternavbridge.model.NavInstruction
import java.lang.reflect.Proxy

/**
 * Safe runtime reflection bridge for Android Automotive OS `android.car.*` APIs on Android 8.1 (API 27)
 * and newer. Avoids compile-time dependency on hidden `car-lib` and prevents `NoClassDefFoundError`
 * on devices where `android.car` is absent.
 */
class AndroidCarReflectionBridge(private val context: Context) {

    companion object {
        private const val TAG = "CarReflect"
        private const val APP_FOCUS_SERVICE = "app_focus"
        private const val CAR_NAVIGATION_SERVICE = "car_navigation_service"
        private const val APP_FOCUS_TYPE_NAVIGATION = 1
    }

    private var carInstance: Any? = null
    private var appFocusManager: Any? = null
    private var navStatusManager: Any? = null
    private var ownershipCallbackProxy: Any? = null

    @Volatile
    private var isConnecting = false

    fun ensureConnected(): Boolean {
        if (carInstance != null) return true
        if (isConnecting) return false

        return try {
            val carClass = Class.forName("android.car.Car")

            // Try API 29+ static factory: Car.createCar(Context)
            val modernCreate = runCatching {
                carClass.getMethod("createCar", Context::class.java)
            }.getOrNull()

            if (modernCreate != null) {
                carInstance = modernCreate.invoke(null, context.applicationContext)
                if (carInstance != null) {
                    DiagnosticLogger.info(TAG, "Połączono z android.car.Car (API 29+ createCar).")
                    initManagers()
                    return true
                }
            }

            // Fallback for Android 8.1 (API 27) AAOS: Car.createCar(Context, ServiceConnection) + connect()
            val legacyCreate = carClass.getMethod(
                "createCar",
                Context::class.java,
                ServiceConnection::class.java
            )
            isConnecting = true
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    isConnecting = false
                    DiagnosticLogger.info(TAG, "android.car.Car ServiceConnection połączony ($name).")
                    initManagers()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    isConnecting = false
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
                initManagers()
                true
            } else {
                isConnecting = false
                DiagnosticLogger.warn(TAG, "Car.createCar() zwróciło null.")
                false
            }
        } catch (e: ClassNotFoundException) {
            isConnecting = false
            DiagnosticLogger.warn(TAG, "Biblioteka android.car niedostępna na tym urządzeniu.")
            false
        } catch (e: SecurityException) {
            isConnecting = false
            DiagnosticLogger.error(TAG, "SecurityException podczas łączenia z android.car.Car", e)
            false
        } catch (t: Throwable) {
            isConnecting = false
            DiagnosticLogger.error(TAG, "Błąd inicjalizacji android.car.Car", t)
            false
        }
    }

    private fun initManagers() {
        val car = carInstance ?: return
        try {
            val getCarManager = car.javaClass.getMethod("getCarManager", String::class.java)
            appFocusManager = runCatching { getCarManager.invoke(car, APP_FOCUS_SERVICE) }.getOrNull()
            navStatusManager = runCatching { getCarManager.invoke(car, CAR_NAVIGATION_SERVICE) }.getOrNull()

            DiagnosticLogger.info(
                TAG,
                "Managery AAOS: CarAppFocusManager=${appFocusManager != null}, " +
                    "CarNavigationStatusManager=${navStatusManager != null}"
            )
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Błąd pobierania managerów z android.car.Car", t)
        }
    }

    /**
     * Requests APP_FOCUS_TYPE_NAVIGATION from CarAppFocusManager.
     */
    fun requestNavigationFocus(): Boolean {
        if (!ensureConnected()) return false
        val manager = appFocusManager ?: run {
            DiagnosticLogger.warn(TAG, "CarAppFocusManager niedostępny.")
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
                ) { _, method, args ->
                    when (method.name) {
                        "onAppFocusOwnershipGranted" -> {
                            DiagnosticLogger.info(TAG, "CarAppFocusManager: przyznano APP_FOCUS_TYPE_NAVIGATION.")
                        }
                        "onAppFocusOwnershipLost" -> {
                            DiagnosticLogger.warn(TAG, "CarAppFocusManager: utracono APP_FOCUS_TYPE_NAVIGATION.")
                        }
                    }
                    null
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
                "CarAppFocusManager.requestAppFocus(NAVIGATION) -> wynik=$result (1=SUCCEEDED)"
            )
            result == 1
        } catch (e: SecurityException) {
            DiagnosticLogger.error(TAG, "SecurityException przy requestAppFocus(NAVIGATION)", e)
            false
        } catch (t: Throwable) {
            DiagnosticLogger.error(TAG, "Błąd wywołania requestAppFocus", t)
            false
        }
    }

    fun abandonNavigationFocus() {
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
            DiagnosticLogger.info(TAG, "CarAppFocusManager.abandonAppFocus(NAVIGATION) wykonane.")
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "abandonAppFocus pominięte: ${t.message}")
        }
    }

    /**
     * Attempts to send a raw navigation bundle via AAOS 8.1 CarNavigationStatusManager.sendEvent(1, bundle).
     */
    fun sendLegacyClusterEvent(instruction: NavInstruction) {
        val manager = navStatusManager ?: return
        try {
            val bundle = Bundle().apply {
                putString("street_name", instruction.streetName)
                putString("distance_text", instruction.distanceText)
                putDouble("distance_meters", instruction.distanceMeters)
                putInt("maneuver_type", instruction.direction.carAppManeuverType)
                putString("cue", instruction.cueText)
            }
            val sendEvent = manager.javaClass.getMethod(
                "sendEvent",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            sendEvent.invoke(manager, 1, bundle)
            DiagnosticLogger.info(TAG, "CarNavigationStatusManager.sendEvent(1, bundle) wysłane.")
        } catch (e: SecurityException) {
            DiagnosticLogger.error(TAG, "SecurityException w CarNavigationStatusManager.sendEvent", e)
        } catch (t: Throwable) {
            DiagnosticLogger.warn(TAG, "CarNavigationStatusManager.sendEvent niedostępne: ${t.message}")
        }
    }
}
