package app.stikling

import android.os.Looper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceAppearancePreferencesTest {
    @Test
    fun choiceDefaultsOffAndNewPreferencesSeeBothSavedValues() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = DeviceAppearancePreferences(context)
        assertFalse(preferences.systemColours)

        preferences.systemColours = true
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(DeviceAppearancePreferences(context).systemColours)

        preferences.systemColours = false
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(DeviceAppearancePreferences(context).systemColours)
    }
}
