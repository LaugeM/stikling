package app.stikling.settings

import android.util.Log
import androidx.compose.runtime.compositionLocalOf
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.settings.personalUnits
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.datetime.TimeZone

/** The units the person reads lengths and temperatures in. */
internal val LocalUnits = compositionLocalOf { PlantFormUnits() }

internal suspend fun StiklingApplication.unitsOf(active: ActiveRecords): PlantFormUnits = try {
    records.open().personalUnits(active.person, TimeZone.currentSystemDefault())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.e("Units", "The units could not be read: ${e.javaClass.name}")
    PlantFormUnits()
}
