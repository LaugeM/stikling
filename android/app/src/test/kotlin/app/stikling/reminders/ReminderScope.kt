package app.stikling.reminders

import app.stikling.StiklingApplication
import kotlinx.coroutines.CoroutineScope
import org.robolectric.RuntimeEnvironment

/** Where the test's own app does the work no screen waits for. */
internal val reminderScope: CoroutineScope get() = (RuntimeEnvironment.getApplication() as StiklingApplication).appScope
