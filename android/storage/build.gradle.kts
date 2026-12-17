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
