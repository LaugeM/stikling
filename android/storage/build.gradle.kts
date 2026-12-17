plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)
}

sqldelight {
    databases {
        create("RecordDatabase") {
            packageName.set("app.stikling.storage.db")
        }
    }
}

dependencies {
    api(project(":core"))
    api(libs.sqldelight.runtime)
    implementation(libs.kotlinx.coroutines)

    testImplementation(project(":storage-contract"))
    testImplementation(kotlin("test"))
    testImplementation(libs.sqldelight.sqlite.driver)
}

val goldenVectors = providers.environmentVariable("STIKLING_GOLDEN_VECTORS")
    .orElse(rootDir.resolve("../tests/golden-vectors").canonicalPath)

tasks.named<Test>("test") {
    inputs.dir(goldenVectors).withPropertyName("goldenVectors")
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}
