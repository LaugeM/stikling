// Syncs the Kotlin engine with the real API. Only in the build with -Pstikling.live=<API URL>,
// so the release build never sees it or what it depends on.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(project(":storage"))
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines)
    testImplementation(libs.ktor.client.java)
    testImplementation(libs.sqldelight.sqlite.driver)
}

val apiUrl = providers.gradleProperty("stikling.live")
// The API's Development settings hold the key the test people's tokens are signed with.
val apiSettings = rootDir.resolve("../src/Stikling.Api/appsettings.Development.json").canonicalPath

tasks.test {
    systemProperty("stikling.live", apiUrl.get())
    systemProperty("stikling.settings", apiSettings)
    // The answer depends on the running API, so a passing run is never reused.
    outputs.upToDateWhen { false }
}
