plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.serialization)
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
}

dependencies {
    api(libs.kotlinx.datetime)
    implementation(libs.kotlinx.coroutines)
    implementation(libs.kotlinx.serialization)
    testImplementation(kotlin("test"))
}
