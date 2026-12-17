package app.stikling.core

/**
 * The text of one file in tests/golden-vectors, read by each test target in its own way.
 * Gradle passes the folder in STIKLING_GOLDEN_VECTORS.
 */
expect fun goldenVectors(name: String): String
