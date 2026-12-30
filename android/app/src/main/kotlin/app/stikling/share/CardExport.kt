package app.stikling.share

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.numbers.*
import java.io.File
import kotlinx.coroutines.*

/** A rotation may detach the editor while the encoder is still writing. No activity is kept here. */
internal class CardExport : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var failed by mutableStateOf(false)
    var changed by mutableStateOf(false)
        private set
    private var building: CardPlan? = null
    private var seen: CardPlan? = null

    /** What the page last read, so turning the phone shows it at once and keeps the place on the page. */
    var source: CardSource? = null

    /** True when the page is opened or shows another card, but not when the phone is turned. */
    fun isNew(plan: CardPlan?): Boolean = (seen == null || seen != plan).also { seen = plan }

    /** The page is closed. */
    fun leave() {
        clear()
        seen = null
        source = null
    }
    private var job: Job? = null

    fun follow(plan: CardPlan?) {
        val stale = building != null && building != plan
        if (stale || !busy && (plan == null || file(plan) == null)) clear()
        changed = stale
    }

    private var ready by mutableStateOf<Pair<CardPlan, File>?>(null)
    private var shared = false
    private var photoIdentity: String? = null

    suspend fun checkReady(plan: CardPlan, media: YearMediaAccess) {
        val expected = photoIdentity
        val file = file(plan)
        val current = withContext(Dispatchers.IO) { media.photoIdentity(plan.cards.photoIds()) }
        check(file != null && file == file(plan) && file.isFile && expected == current)
        media.checkOwner()
    }

    fun file(plan: CardPlan) = ready?.takeIf { it.first == plan }?.second
    fun shared() { shared = true }

    fun clear() {
        job?.cancel()
        job = null
        busy = false
        building = null
        changed = false
        failed = false
        if (!shared) ready?.second?.parentFile?.deleteRecursively()
        photoIdentity = null
        ready = null
        shared = false
    }

    override fun onCleared() = clear()

    fun make(plan: CardPlan, media: YearMediaAccess) {
        clear()
        progress = 0f
        busy = true
        building = plan
        job = viewModelScope.launch {
            var output: File? = null
            try {
                val identity = withContext(Dispatchers.IO) {
                    val ids = plan.cards.photoIds()
                    val before = media.photoIdentity(ids)
                    output = YearFiles(media).export(plan.filename) { file ->
                        if (plan.video) {
                            encodeCards(file, plan.cards, media, plan.shots, plan.speed.fade) {
                                if (isActive) progress = it
                            }
                        } else {
                            val card = plan.cards.single()
                            val bitmap = drawYearArtwork(card, if (card.pin) 1000 else 1080, media::photo).bitmap
                            try {
                                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                    check(before == media.photoIdentity(ids))
                    before
                }
                media.checkOwner()
                photoIdentity = identity
                ready = plan to checkNotNull(output)
                output = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) failed = true
            } finally {
                output?.parentFile?.deleteRecursively()
                if (isActive) {
                    busy = false
                    building = null
                }
            }
        }
    }
}
