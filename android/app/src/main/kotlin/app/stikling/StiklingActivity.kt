package app.stikling

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.stikling.core.settings.TextSize
import app.stikling.core.settings.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * An activity in the theme and text size the person has chosen. They are set on the activity itself, since dialogs,
 * sheets, menus and the icons in the system bars all take them from there. Every activity that draws something
 * extends this one.
 */
abstract class StiklingActivity : ComponentActivity() {
    private lateinit var shown: Look

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        shown = (newBase.applicationContext as StiklingApplication).look.state.value
        shown.over(newBase.resources.configuration)?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dialogs and sheets inherit the parent composition. Otherwise keep Android’s own animator scale.
        if (shown.reduceMotion) {
            val root = window.decorView
            root.compositionContext = root.createLifecycleAwareWindowRecomposer(
                coroutineContext = object : MotionDurationScale { override val scaleFactor = 0f }, lifecycle = lifecycle,
            )
        }
        val look = (application as StiklingApplication).look
        // Made again as when the phone is turned, so the open page and what was typed stay
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                look.state.first { it != shown }
                recreate()
            }
        }
    }
}

/** What this changes in the [phone]'s own configuration, or null when that is followed as it is. */
private fun Look.over(phone: Configuration): Configuration? {
    if (this == Look()) return null
    return Configuration().also {
        // Zero leaves the phone's own size alone, also when that is changed later
        it.fontScale = when (textSize) {
            TextSize.Normal -> 0f
            TextSize.Larger -> phone.fontScale * 1.15f
            TextSize.Largest -> phone.fontScale * 1.30f
        }
        language?.let { code -> it.setLocale(java.util.Locale.forLanguageTag(code)) }
        // Change the size of the whole touch surface, including fixed-size icon buttons and sheets.
        if (largeButtons) it.densityDpi = (phone.densityDpi * 1.15f).toInt()
        it.uiMode = when (theme) {
            ThemeMode.System -> Configuration.UI_MODE_NIGHT_UNDEFINED
            ThemeMode.Light -> Configuration.UI_MODE_NIGHT_NO
            ThemeMode.Dark -> Configuration.UI_MODE_NIGHT_YES
        }
    }
}
