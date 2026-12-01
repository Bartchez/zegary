package pl.bartchez.jeepclusternavbridge.bridge

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Trip
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import pl.bartchez.jeepclusternavbridge.R

/**
 * Jetpack Car App Library navigation service (Method A).
 * When an Android Automotive / Android Auto Car App Host binds to this service,
 * it exposes [NavigationManager] so [ClusterNavigationDispatcher] can push [Trip] updates
 * to the instrument cluster (IPC).
 */
class ClusterCarAppService : CarAppService() {

    companion object {
        private const val TAG = "CarAppService"

        @Volatile
        private var navigationManager: NavigationManager? = null

        @Volatile
        private var carContextRef: CarContext? = null

        @Volatile
        private var isNavigating: Boolean = false

        fun isHostBound(): Boolean = navigationManager != null

        fun updateTripOnHost(trip: Trip): Boolean {
            val manager = navigationManager ?: return false
            return try {
                if (!isNavigating) {
                    manager.navigationStarted()
                    isNavigating = true
                    DiagnosticLogger.info(TAG, "NavigationManager.navigationStarted() wywołane.")
                }
                manager.updateTrip(trip)
                DiagnosticLogger.info(TAG, "NavigationManager.updateTrip(trip) wysłane do hosta CarApp.")
                true
            } catch (e: SecurityException) {
                DiagnosticLogger.error(TAG, "SecurityException w NavigationManager.updateTrip", e)
                false
            } catch (t: Throwable) {
                DiagnosticLogger.error(TAG, "Błąd NavigationManager.updateTrip", t)
                false
            }
        }

        fun stopNavigationOnHost() {
            val manager = navigationManager ?: return
            if (!isNavigating) return
            try {
                manager.navigationEnded()
                isNavigating = false
                DiagnosticLogger.info(TAG, "NavigationManager.navigationEnded() wywołane.")
            } catch (t: Throwable) {
                DiagnosticLogger.warn(TAG, "Błąd navigationEnded(): ${t.message}")
            }
        }
    }

    override fun createHostValidator(): HostValidator {
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    }

    override fun onCreateSession(): Session {
        return object : Session() {
            override fun onCreateScreen(intent: Intent): Screen {
                carContextRef = carContext
                try {
                    val manager = carContext.getCarService(NavigationManager::class.java)
                    manager.setNavigationManagerCallback(object : NavigationManagerCallback {
                        override fun onStopNavigation() {
                            isNavigating = false
                            DiagnosticLogger.info(TAG, "Host CarApp zażądał zatrzymania nawigacji.")
                        }

                        override fun onAutoDriveEnabled() {
                            DiagnosticLogger.info(TAG, "Host CarApp zgłosił AutoDriveEnabled.")
                        }
                    })
                    navigationManager = manager
                    DiagnosticLogger.info(TAG, "Sesja CarAppService aktywna – NavigationManager gotowy.")
                } catch (t: Throwable) {
                    DiagnosticLogger.error(TAG, "Nie udało się zainicjalizować NavigationManager", t)
                }

                lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onDestroy(owner: LifecycleOwner) {
                        stopNavigationOnHost()
                        navigationManager = null
                        carContextRef = null
                        DiagnosticLogger.info(TAG, "Sesja CarAppService zakończona.")
                    }
                })

                return ClusterBridgeScreen(carContext)
            }
        }
    }

    private class ClusterBridgeScreen(carContext: CarContext) : Screen(carContext) {
        override fun onGetTemplate(): Template {
            val latest = NavBridgeBus.latestInstruction.value
            val message = if (latest != null) {
                "${latest.direction.displayNamePl} (${latest.distanceText})\n${latest.streetName}"
            } else {
                "JeepClusterNavBridge aktywny. Oczekiwanie na wskazówki z Google Maps lub Yanosik."
            }

            return MessageTemplate.Builder(message)
                .setTitle("JeepClusterNavBridge")
                .setHeaderAction(Action.APP_ICON)
                .setIcon(
                    CarIcon.Builder(
                        IconCompat.createWithResource(carContext, R.drawable.ic_nav_arrow_right)
                    ).build()
                )
                .build()
        }
    }
}
