package app.stikling.photos

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import java.io.File
import java.io.IOException

/**
 * Opens the phone's camera app and photo picker for [activity] and hands what comes back to [Photos]. What the photos
 * are for is saved with the activity, since Android can stop Stikling while the camera is open. The activity makes
 * this when it is itself made, so an answer to an earlier process still finds its way.
 */
internal class PhotoLaunchers(private val activity: ComponentActivity) {
    private val app get() = activity.application as StiklingApplication
    private var permissionPending by mutableStateOf(false)
    private var pictureFile by mutableStateOf<String?>(null)
    val cameraOpen get() = permissionPending || pictureFile != null
    private var pictureTarget: PhotoTarget? = null
    private var pickTarget: PhotoTarget? = null
    /** A dismissed external picker leaves an empty photo-entry sheet without changing any record. */
    var cancelledPick by mutableStateOf<PhotoTarget?>(null)
        private set

    /** The address the camera app gets for one file. A test on Windows needs another one. */
    internal var addressOf: (File) -> Uri = { FileProvider.getUriForFile(activity, PhotoInbox.authority(activity), it) }

    private val camera = activity.registerForActivityResult(TakeOnePicture()) { saved ->
        val file = pictureFile?.let(::File) ?: return@registerForActivityResult
        pictureFile = null
        if (saved && file.length() > 0) app.photos.taken(file, pictureTarget) else {
            app.photos.notTaken(file)
            cancelledPick = pictureTarget
        }
    }

    private val picker = activity.registerForActivityResult(PickMultipleVisualMedia()) {
        if (it.isEmpty()) cancelledPick = pickTarget else app.photos.add(it, pickTarget)
    }

    // Android also requires the declared camera permission for ACTION_IMAGE_CAPTURE.
    private val permission = activity.registerForActivityResult(RequestPermission()) { granted ->
        permissionPending = false
        val target = pictureTarget
        pictureTarget = null
        if (granted) launchCamera(target)
        else {
            cancelledPick = target
            Toast.makeText(activity, R.string.camera_denied, Toast.LENGTH_LONG).show()
        }
    }

    init {
        activity.savedStateRegistry.registerSavedStateProvider(KEY) {
            Bundle().apply {
                putBoolean("permissionPending", permissionPending)
                putString("file", pictureFile)
                putString("picture", pictureTarget?.save())
                putString("pick", pickTarget?.save())
            }
        }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                val state = activity.savedStateRegistry.consumeRestoredStateForKey(KEY)
                if (state == null) app.photos.recoverCamera() else {
                    restore(state)
                    // The camera can still be writing its file, but photos that were cut off on their way in go on
                    app.photos.load()
                }
            }
        })
    }

    private fun restore(state: Bundle) {
        permissionPending = state.getBoolean("permissionPending")
        pictureFile = state.getString("file")
        pictureTarget = state.getString("picture")?.let(::target)
        pickTarget = state.getString("pick")?.let(::target)
    }

    /** With no [target] the photo waits on the Add photos page. */
    fun takePhoto(target: PhotoTarget?) {
        // A second fast tap must not replace the first plant's destination or launch another camera.
        if (cameraOpen) return
        cancelledPick = null
        if (activity.cameraAllowed()) launchCamera(target) else {
            permissionPending = true
            pictureTarget = target
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchCamera(target: PhotoTarget?) {
        try {
            val file = app.photos.newCameraFile()
            pictureFile = file.path
            pictureTarget = target
            try {
                camera.launch(addressOf(file))
            } catch (_: ActivityNotFoundException) {
                pictureFile = null
                app.photos.notTaken(file)
                app.photos.noApp(target)
            } catch (_: SecurityException) {
                pictureFile = null
                app.photos.notTaken(file)
                cancelledPick = target
                Toast.makeText(activity, R.string.camera_denied, Toast.LENGTH_LONG).show()
            }
        } catch (_: IOException) {
            app.photos.noRoom(target)
        }
    }

    fun chooseFromGallery(target: PhotoTarget?) {
        cancelledPick = null
        pickTarget = target
        try {
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            app.photos.noApp(target)
        }
    }

    private fun PhotoTarget.save() = saveTarget(this)

    private fun target(text: String): PhotoTarget = readTarget(text)

    private companion object {
        const val KEY = "photos"
    }
}

/** The text a target is saved as with the activity, so an answer to an earlier process still finds its way. */
internal fun saveTarget(target: PhotoTarget): String =
    "${if (target.draft) "Draft:${target.type.name}" else target.type.name}|${target.id}|${target.space.id}"

/** The target a saved text means. A text the older version saved says only Draft, and that was a plant. */
internal fun readTarget(text: String): PhotoTarget {
    val (type, id, space) = text.split('|', limit = 3)
    val draft = type.startsWith("Draft")
    val subjectType = if (draft) SubjectType.valueOf(type.substringAfter(':', SubjectType.Plant.name))
        else SubjectType.valueOf(type)
    return PhotoTarget(RecordSpace(RecordOwner.Collection, space), subjectType, id, draft)
}

/** Newer versions of Android no longer let the camera write to the file unless the intent says so. */
internal class TakeOnePicture : TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent = super.createIntent(context, input).apply {
        clipData = ClipData.newRawUri(null, input)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
}

internal fun Context.cameraAllowed() =
    checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
