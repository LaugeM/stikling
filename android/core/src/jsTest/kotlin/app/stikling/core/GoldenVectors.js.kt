package app.stikling.core

private external val process: dynamic

private external fun require(module: String): dynamic

actual fun goldenVectors(name: String): String {
    val folder = checkNotNull(process.env.STIKLING_GOLDEN_VECTORS as String?) { "Run the tests through Gradle." }
    return require("fs").readFileSync("$folder/$name.json", "utf8") as String
}
