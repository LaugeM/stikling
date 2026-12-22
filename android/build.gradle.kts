import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsRootPlugin
import org.jetbrains.kotlin.gradle.targets.js.npm.LockFileMismatchReport
import org.jetbrains.kotlin.gradle.targets.js.npm.NpmExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.serialization) apply false
    alias(libs.plugins.sqldelight) apply false
}

// The JavaScript targets need Node and npm, which the Android build never uses. CI turns
// them on with -Pstikling.js=true to run the shared tests on JavaScript too, with the Node
// and npm on the PATH, so the build declares no download sites besides Maven.
val withJs = providers.gradleProperty("stikling.js").map(String::toBoolean).getOrElse(false)

if (withJs) {
    allprojects {
        plugins.withType<NodeJsPlugin> { the<NodeJsEnvSpec>().download.set(false) }
    }
    plugins.withType<NodeJsRootPlugin> {
        the<NodeJsEnvSpec>().download.set(false)
        // Test tools the Kotlin plugin still brings in old versions of, with known vulnerabilities.
        the<NpmExtension>().apply {
            override("ws", "8.23.0")
            override("minimatch", "11.0.21")
            override("serialize-javascript", "7.1.3")
        }
        // The lock file is the one npm writes on Linux, as in CI. On Windows the Kotlin plugin
        // writes the workspace paths in it with backslashes, so a difference there only warns.
        if (System.getProperty("os.name").startsWith("Windows")) {
            the<NpmExtension>().packageLockMismatchReport.set(LockFileMismatchReport.WARNING)
        }
    }
}
