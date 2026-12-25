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
            // The app keeps this database on the phone, so every schema change after version 1 is a
            // migration (.sqm). The schema of each version is kept here and the migrations are
            // checked against it.
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
            verifyMigrations.set(true)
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
    // Node runs every JavaScript file under a directory named "test", including Gradle's report.
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/unit-tests"))
    inputs.dir(goldenVectors)
        .withPropertyName("goldenVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    environment("STIKLING_GOLDEN_VECTORS", goldenVectors.get())
}

// Run the migration check with the tests, so a schema change without a migration fails the usual checks.
tasks.named("test") { dependsOn("verifySqlDelightMigration") }

// Run by hand only. No check depends on it.
tasks.register<JavaExec>("benchmark") {
    description = "Measures the screens with a large made-up collection. See BENCHMARK.md."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "app.stikling.storage.perf.BenchmarkKt"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
}
