package app.stikling.core

import java.io.File

actual fun goldenVectors(name: String): String {
    val folder = checkNotNull(System.getenv("STIKLING_GOLDEN_VECTORS")) { "Run the tests through Gradle." }
    return File(folder, "$name.json").readText()
}
