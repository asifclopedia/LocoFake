# LocoFake: QA mock-GPS utility (sideload only)

Kotlin, views-only UI, minSdk 26, targetSdk 35. Dependencies: androidx.core-ktx, kotlinx-coroutines-android.
Persistence: SharedPreferences + org.json (deliberately not Room/DataStore: tiny data, no kapt/ksp).

## Build (no Android Studio)
Requires JDK 17, Android SDK (platforms;android-35, build-tools 35.x), Gradle 8.9.

    export ANDROID_HOME=$HOME/android-sdk        # or write sdk.dir=... in local.properties
    gradle wrapper --gradle-version 8.9          # once; creates ./gradlew
    ./gradlew assembleDebug                      # -> app/build/outputs/apk/debug/app-debug.apk
    adb install -r app/build/outputs/apk/debug/app-debug.apk

The debug APK is auto-signed with the debug key and installs as-is.
No local SDK? Push the repo to GitHub; `.github/workflows/build.yml` builds the debug APK as an artifact.

## Release build + manual signing

    ./gradlew assembleRelease
    keytool -genkeypair -v -keystore locofake.jks -alias locofake -keyalg RSA -keysize 2048 -validity 10000
    zipalign -p -f 4 app/build/outputs/apk/release/app-release-unsigned.apk locofake-aligned.apk
    apksigner sign --ks locofake.jks --out locofake-release.apk locofake-aligned.apk
    apksigner verify --verbose locofake-release.apk

## First run on the phone
1. Enable Developer options (tap Build number 7x).
2. Developer options > Select mock location app > LocoFake.
3. Open LocoFake > Grant permissions; set Battery to Unrestricted.
4. Turn off Wi-Fi/Bluetooth scanning (Location settings) to reduce Fused rubber-banding.
5. Start, then verify in Maps before relying on or sharing the position.
Stop with the notification's "Stop & Clear" or the in-app button. Swiping from Recents also tears down.

## Files
Store.kt (models, prefs, log) · Geo.kt (GPX, path playback) · MockService.kt (engine) ·
Notifs.kt (channels, BootReceiver) · Readiness.kt (checks, intents) · MainActivity.kt (UI)
