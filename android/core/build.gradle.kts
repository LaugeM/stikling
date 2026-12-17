plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)
    jvm()

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.datetime)
            implementation(libs.kotlinx.coroutines)
            api(libs.kotlinx.serialization)
            api(libs.sqldelight.runtime)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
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

tasks.named<Test>("jvmTest") {
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
}
