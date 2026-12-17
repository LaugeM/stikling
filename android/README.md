# Stikling for Android

The debug app opens on Today. Plants and Propagate have empty pages. Settings under More can use system colours on Android 12 and later. This choice stays on the device and is off by default. The app has no records, account or sync yet.

## Build

Use JDK 21 and the Android SDK with platform 37.2 and Build Tools 36.0.0. Android Studio can install them in SDK Manager. Open this directory as a project and select JDK 21 for Gradle.

For a command line build, set `JAVA_HOME` to the JDK and `ANDROID_HOME` to the SDK. You can also give Gradle the SDK path in an untracked `local.properties` here. On Windows, use forward slashes and escape the drive colon, for example `sdk.dir=C\:/Android/Sdk`.

From this directory run the following command. In PowerShell, use `.\gradlew.bat` in place of `./gradlew`.

```sh
./gradlew :core:jvmTest :storage:test :storage-contract:jvmTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The wrapper downloads Gradle on the first run. The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Only the debug variant is enabled. Android creates a local debug key on the first build.

`:core` and `:storage-contract` can also build for JavaScript, so their code can later run in the web app. The target is off by default, and the Android build never needs Node or npm. To run their tests on JavaScript too, put Node 24 on the PATH and run:

```sh
./gradlew :core:allTests :storage-contract:allTests -Pstikling.js=true
```

The tests read the golden vectors in `../tests/golden-vectors`, or the folder in `STIKLING_GOLDEN_VECTORS`. The npm lock file for the test tools is `kotlin-js-store/package-lock.json`.

## Live sync test

`:live-sync` syncs the Kotlin engine with the real API. Each test device has its own database in memory and signs in as a new test person with the API's Development test sign-in. The tests check that records and settings reach a second device, that the newest edit wins and a deletion stays deleted, what a helper may send, and what happens when someone is removed from a collection. A record keeps its exact text, unknown fields included, when it is written in the form the API writes. The API writes other escapes, emoji and spacing again in its own form, so for those the test checks the values.

The test needs Docker and a running API, so it is off by default: `:live-sync` is only part of the build with `-Pstikling.live=<API URL>`, and the release build never sees it. Start the API from the repo root, then run the test from this directory:

```sh
docker compose up --build --detach
./gradlew :live-sync:test -Pstikling.live=http://localhost:5180
```

The first command returns before the API is ready. It is ready when `http://localhost:5180/health/live` answers.

## Run

Start an emulator or connect a phone with USB debugging enabled. Use Android 8.0 (API 26) or later. Run `./gradlew :app:installDebug` and open Stikling from the launcher. The app follows the device language and light or dark theme.

## Code

- `:core` holds rules and unit tests in Kotlin Multiplatform, with the code in `commonMain` and a `jvm()` target that `:app` uses. It defines the `RecordStore` interface and holds no storage code. Keep it free of Android and JVM APIs.
- `:core` syncs personal settings and collection records through a Ktor client supplied by the app.
- `:storage` stores the records in SQLite through SQLDelight on the phone. It is a plain JVM module.
- `:storage-contract` holds the in-memory `RecordStore` and the contract tests every `RecordStore` passes.
- `:live-sync` holds the live sync test and no app code.
- `:app` holds the Compose screens, theme and Android resources. English strings live in `res/values/strings.xml` and Danish in `res/values-da/strings.xml` under `app/src/main`.
- [The version catalog](gradle/libs.versions.toml) lists the plugins and libraries. Use open source dependencies from Google Maven or Maven Central.

The display font is the web app’s [Bricolage Grotesque](../src/Stikling.Web/wwwroot/fonts/bricolage-grotesque-latin.woff2), decompressed to a variable TrueType font with FontTools. Its [SIL Open Font License](app/src/main/assets/OFL.txt) is included in the APK.
