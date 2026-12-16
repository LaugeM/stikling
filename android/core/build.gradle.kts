plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)
}

sqldelight {
    databases {
        create("RecordDatabase") {
            packageName.set("app.stikling.core.storage.db")
        }
    }
}

tasks.test {
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
}

dependencies {
    api(libs.kotlinx.datetime)
    implementation(libs.kotlinx.coroutines)
    api(libs.kotlinx.serialization)
    api(libs.sqldelight.runtime)
    testImplementation(kotlin("test"))
    testImplementation(libs.sqldelight.sqlite.driver)
}
