import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsRootPlugin
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.serialization)
    alias(libs.plugins.sqldelight)
}

// The JavaScript target needs Node and npm, which the Android build never uses. CI turns
// it on with -Pstikling.js=true to run the shared tests on JavaScript too, with the Node
// and npm on the PATH, so the build declares no download sites besides Maven.
val withJs = providers.gradleProperty("stikling.js").map(String::toBoolean).getOrElse(false)

if (withJs) {
    plugins.withType<NodeJsPlugin> { the<NodeJsEnvSpec>().download.set(false) }
    rootProject.plugins.withType<NodeJsRootPlugin> { rootProject.the<NodeJsEnvSpec>().download.set(false) }
}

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
            api(libs.kotlinx.datetime)
            implementation(libs.kotlinx.coroutines)
            api(libs.kotlinx.serialization)
            api(libs.sqldelight.runtime)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(libs.sqldelight.sqlite.driver)
        }
    }
}

sqldelight {
    databases {
        create("RecordDatabase") {
            packageName.set("app.stikling.core.storage.db")
        }
    }
}

val goldenVectors = providers.environmentVariable("STIKLING_GOLDEN_VECTORS")
    .orElse(rootDir.resolve("../tests/golden-vectors").canonicalPath)

tasks.named<Test>("jvmTest") {
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
    inputs.dir(goldenVectors).withPropertyName("goldenVectors")
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}

tasks.withType<KotlinJsTest>().configureEach {
    inputs.dir(goldenVectors).withPropertyName("goldenVectors")
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}
