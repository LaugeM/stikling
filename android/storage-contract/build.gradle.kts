plugins {
    alias(libs.plugins.kotlin.multiplatform)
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
            api(project(":core"))
            api(kotlin("test"))
            api(libs.kotlinx.coroutines)
            api(libs.kotlinx.coroutines.test)
        }
        // kotlin("test") gives the common test API, but each platform's main compilation also
        // needs its framework artifact for the actual @Test annotation.
        jvmMain.dependencies {
            implementation(kotlin("test-junit"))
        }
        if (withJs) {
            jsMain.dependencies {
                implementation(kotlin("test-js"))
            }
        }
    }
}

tasks.named<Test>("jvmTest") {
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
}
