import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.serialization)
}

// The JavaScript target is off by default; CI turns it on with -Pstikling.js=true.
val withJs = providers.gradleProperty("stikling.js").map(String::toBoolean).getOrElse(false)

kotlin {
    jvmToolchain(21)
    jvm()
    if (withJs) {
        js {
            nodejs()
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.ktor.client.core)
            implementation(libs.kotlinx.coroutines)
            api(libs.kotlinx.datetime)
            api(libs.kotlinx.serialization)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
    }
}

val goldenVectors = providers.environmentVariable("STIKLING_GOLDEN_VECTORS")
    .orElse(rootDir.resolve("../tests/golden-vectors").canonicalPath)

tasks.named<Test>("jvmTest") {
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
    inputs.dir(goldenVectors)
        .withPropertyName("goldenVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}

tasks.withType<KotlinJsTest>().configureEach {
    useMocha {
        timeout = "5000"
    }
    inputs.dir(goldenVectors)
        .withPropertyName("goldenVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}
