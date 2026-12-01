# JeepClusterNavBridge

Lekka aplikacja na Androida (Kotlin / Gradle) przeznaczona dla odblokowanej jednostki głównej **Uconnect 5** w **Jeep Grand Cherokee WL** z systemem **Android 8.1** (`minSdk = 27`, `targetSdk = 33`, `armeabi-v7a` / `arm64-v8a`).

Aplikacja przechwytuje aktywne wskazówki nawigacyjne Turn-by-Turn z **Google Maps** (`com.google.android.apps.maps`) oraz **Yanosika** (`pl.neptis.yanosik.mobi.android`) i przekazuje je do warstwy systemowej Android Automotive / Uconnect 5 w celu wyświetlenia strzałek i dystansu na cyfrowym liczniku (IPC).

## Główne funkcje

- **Interfejs samochodowy (Dark Mode):** duże, kontrastowe przyciski (min. 64 dp), wygodne do obsługi na ekranie dotykowym Uconnect 5.
- **Podgląd na żywo:** ikona manewru (bitmapa z powiadomienia lub wektor), dystans, nazwa ulicy oraz pakiet źródłowy.
- **Przycisk testowy (`TESTUJ STRZAŁKĘ NA ZEGARACH`):** wysyła manewr testowy (*skręt w prawo za 200 m w ul. Testową*) przez wszystkie aktywne kanały.
- **3 niezależne kanały przekazywania (z przełącznikami w UI):**
  - **Metoda A:** `CarAppFocusManager` (`APP_FOCUS_TYPE_NAVIGATION` przez bezpieczną refleksję zgodną z Android 8.1 AAOS) + `androidx.car.app.navigation.NavigationManager` (`updateTrip` z `Trip`, `Step`, `Maneuver`, `TravelEstimate`) + fallback `CarNavigationStatusManager`.
  - **Metoda B:** Powiadomienie `IMPORTANCE_HIGH` / `CATEGORY_NAVIGATION` wzbogacone o `CarAppExtender` z bitmapą manewru.
  - **Metoda C:** Broadcast Intents (`com.android.car.navigation.ACTION_NAVIGATION_STATE`, `com.fca.uconnect.ACTION_NAV_TBT_UPDATE`, `android.intent.action.NAVIGATION_TBT_UPDATE`) oraz konsola diagnostyczna w UI do podglądu ewentualnych `SecurityException`.
- **Google Maps dla Androida 8.1:** szybkie przyciski otwierające kompatybilną wersję na APKMirror (`11.118.0102`, API 27) oraz pełną listę wydań.
- **Auto-aktualizacja z GitHub Releases:** sprawdzanie `https://api.github.com/repos/Bartchez/zegary/releases/latest`, pobieranie pliku `.apk` przez OkHttp i instalacja przez `FileProvider`.

## Konfiguracja repozytorium GitHub

Stałe repozytorium znajdują się na górze pliku `app/src/main/java/pl/bartchez/jeepclusternavbridge/updater/GitHubUpdater.kt`:

```kotlin
const val DEFAULT_GITHUB_OWNER = "Bartchez"
const val DEFAULT_GITHUB_REPO = "zegary"
```

## Budowanie projektu

1. Otwórz folder projektu w **Android Studio** (JDK 17, Android SDK 34).
2. Zsynchronizuj Gradle i zbuduj APK (`Build -> Build Bundle(s) / APK(s) -> Build APK(s)`).
3. Aby opublikować aktualizację OTA w GitHub Releases:
   - Zwiększ `versionCode` i `versionName` w `app/build.gradle.kts` (np. `"1.0.1"`).
   - Utwórz nowy Release na GitHubie z tagiem np. `v1.0.1` i załącz plik `.apk` w sekcji **Assets**.
