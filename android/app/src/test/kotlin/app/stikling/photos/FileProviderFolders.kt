package app.stikling.photos

import androidx.core.content.FileProvider

/** FileProvider remembers its folders for the whole process, and each test has new ones. */
internal fun forgetFileProviderFolders() {
    (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
}
