import java.util.zip.CRC32

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
}

// Signing comes from the environment only, so nothing about the key is in the repository. Without
// these the release APK is unsigned, which is what F-Droid and CI build.
val signingNames = listOf("STIKLING_KEYSTORE", "STIKLING_KEYSTORE_PASSWORD", "STIKLING_KEY_ALIAS")
val signing = signingNames.mapNotNull { providers.environmentVariable(it).orNull?.ifBlank { null } }
if (signing.size !in listOf(0, signingNames.size)) {
    throw GradleException("To sign the release build, set all of ${signingNames.joinToString()}. To leave it unsigned, set none.")
}

android {
    namespace = "app.stikling"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.stikling"
        minSdk = 26
        targetSdk = 37
        // Play needs a higher version code for each upload, which CI sets. It defaults to 1 locally.
        versionCode = providers.environmentVariable("STIKLING_VERSION_CODE").orNull?.let { raw ->
            raw.toIntOrNull()?.takeIf { it > 0 }
                ?: throw GradleException("STIKLING_VERSION_CODE must be a positive whole number, got \"$raw\".")
        } ?: 1
        versionName = "0.1"
        // AppAuth's own redirect activity is replaced in the manifest by the App Link filter.
        manifestPlaceholders["appAuthRedirectScheme"] = "app.stikling.unused"
    }

    if (signing.isNotEmpty()) {
        signingConfigs.create("release") {
            val (keystore, password, alias) = signing
            storeFile = file(keystore)
            storePassword = password
            keyAlias = alias
            // A PKCS12 keystore has one password for the store and the key.
            keyPassword = password
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            // The commit would be written into the APK, and a copy of the source without git has none.
            vcsInfo.include = false
        }
        // The release build with the debug key and an id of its own, so it installs next to the
        // app on a phone and what R8 made can be tried without touching that app's data.
        create("releaseCheck") {
            initWith(getByName("release"))
            applicationIdSuffix = ".check"
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    bundle {
        language {
            // Keep every language in the bundle, so Play does not strip the app's own language choice.
            enableSplit = false
        }
    }

    // The five already-prepared photos from the web example, available without a connection.
    sourceSets.getByName("main").assets.srcDir("../../src/Stikling.Web/wwwroot/example")

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // With an NDK installed Gradle strips AndroidX's prebuilt library, and without one it doesn't.
    // Leave it as it came, so the APK is the same on every machine.
    packaging.jniLibs.keepDebugSymbols += "**/*.so"

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

// The plant form suggests names from the web app's own file, copied in when the app is built so there is only one.
abstract class CopyPlantNames : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val names: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        // Git gives the file other line endings on Windows, and the app has to be the same wherever it is built
        for (file in names) assets.file(file.name).get().asFile.writeText(file.readText().replace("\r\n", "\n"))
    }
}

val copyPlantNames = tasks.register<CopyPlantNames>("copyPlantNames") {
    names.from(listOf("plant-names", "plant-care", "plant-regions", "everyday-names.da", "everyday-names.en", "first-roots").map {
        layout.projectDirectory.file("../../src/Stikling.Web/wwwroot/data/$it.json")
    })
}
androidComponents.onVariants { it.sources.assets?.addGeneratedSourceDirectory(copyPlantNames, CopyPlantNames::assets) }

// The guides, Help and What's new are the web app's text, made ready for the app by tools/app-text. The guides' photos
// are the web app's own files.
abstract class CopyAppTexts : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val texts: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val photos: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        val root = assets.get().asFile
        root.deleteRecursively()
        for (file in texts) root.resolve("app-text/${file.name}").apply { parentFile.mkdirs() }
            .writeText(file.readText().replace("\r\n", "\n"))
        for (file in photos) file.copyTo(root.resolve("guide-photos/${file.name}"))
    }
}

val copyAppTexts = tasks.register<CopyAppTexts>("copyAppTexts") {
    texts.from(fileTree("../../tools/app-text/generated") { include("*.json") })
    photos.from(fileTree("../../src/Stikling.Web/wwwroot/img/guides") { include("*.webp") })
}
androidComponents.onVariants { it.sources.assets?.addGeneratedSourceDirectory(copyAppTexts, CopyAppTexts::assets) }

// The history tests read the web's examples, as the tests of :core do.
val goldenVectors = providers.environmentVariable("STIKLING_GOLDEN_VECTORS")
    .orElse(rootDir.resolve("../tests/golden-vectors").canonicalPath)
val testForks = providers.gradleProperty("stikling.testForks").map(String::toInt).getOrElse(1)

// CI runs the tests in two halves at once, with -Pstikling.testHalf=1 and 2. A class is in one of them by its name, so
// a new one is never left out. Without the property all of them run. The seed is part of the name that is
// split, so the cache of a half from another split is never taken for this one, and bumping it rebalances.
val testHalf = providers.gradleProperty("stikling.testHalf").map(String::toInt).orNull
require(testHalf in listOf(null, 1, 2)) { "stikling.testHalf is 1 or 2" }
val testHalfSeed = "v3:"

tasks.withType<Test>().configureEach {
    if (testHalf != null) {
        inputs.property("testHalf", "$testHalf:$testHalfSeed")
        exclude { file ->
            // A class inside another goes with it
            val name = file.path.removeSuffix(".class").substringBefore('$')
            !file.isDirectory && CRC32().apply { update("$testHalfSeed$name".toByteArray()) }.value % 2 != testHalf - 1L
        }
    }
    maxParallelForks = testForks
    // Gradle gives 512 MB. What the tests leave behind adds up in a fork, and one of them ran out at 1 GB.
    maxHeapSize = "2g"
    inputs.dir(goldenVectors)
        .withPropertyName("goldenVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}

dependencies {
    implementation(project(":core"))
    implementation(project(":storage"))
    implementation(libs.kotlinx.coroutines)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing)
    implementation(libs.appauth)
    implementation(libs.ktor.client.android)
    implementation(libs.sqldelight.android.driver)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.work.runtime)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(project(":storage-contract"))
    testImplementation(libs.junit4)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.work.testing)
}
