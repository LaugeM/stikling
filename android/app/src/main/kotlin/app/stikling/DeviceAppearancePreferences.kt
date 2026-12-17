package app.stikling

import android.content.Context

/** Appearance belongs to this installation, not to a collection or account. */
internal class DeviceAppearancePreferences(context: Context) {
    private val preferences = context.getSharedPreferences("device_appearance", Context.MODE_PRIVATE)

    var systemColours: Boolean
        get() = preferences.getBoolean("system_colours", false)
        set(value) {
            preferences.edit().putBoolean("system_colours", value).apply()
        }
}
