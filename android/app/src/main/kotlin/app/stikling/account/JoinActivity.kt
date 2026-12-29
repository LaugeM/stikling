package app.stikling.account

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.BuildConfig
import app.stikling.DeviceAppearancePreferences
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncHttpException
import app.stikling.problems.*
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import net.openid.appauth.browser.AnyBrowserMatcher
import net.openid.appauth.browser.BrowserSelector
import org.json.JSONObject

internal const val JOIN_BASE = "https://stikling.app/join/"
private val tokenPattern = Regex("[A-Za-z0-9_-]{22}")
internal fun validInviteToken(token: String) = tokenPattern.matches(token)
internal fun inviteToken(link: String?): String? {
    val uri = Uri.parse(link?.trim() ?: return null)
    if (!uri.scheme.equals("https", true) || !uri.encodedAuthority.equals("stikling.app", true)) return null
    val path = uri.encodedPath ?: return null
    if (!path.startsWith("/join/")) return null
    return path.removePrefix("/join/").removeSuffix("/").takeIf(::validInviteToken)
}

internal class Preview(val collection: String, val by: String?, val role: CollectionRole, val manages: Boolean,
                       val plants: Int, val cuttings: Int)

internal suspend fun previewInvite(client: HttpClient, token: String): Preview? {
    require(validInviteToken(token))
    // The preview is public. Never send the account credential to this endpoint.
    val response = client.get("${AccountConfig.API_BASE}/invites/$token") {
        headers.append("X-Stikling-Android", BuildConfig.VERSION_CODE.toString())
    }
    if (response.status.value in setOf(404, 410)) return null
    if (response.status.value != 200) throw SyncHttpException(response.status.value)
    val data = JSONObject(response.bodyAsText())
    return Preview(data.getString("collectionName"), data.optString("invitedByName").takeUnless { data.isNull("invitedByName") },
        CollectionRole.entries.find { it.name.equals(data.getString("role"), true) } ?: CollectionRole.Viewer,
        data.getBoolean("managesPeople"), data.getInt("plants"), data.getInt("cuttings"))
}

// /invites/{token}/accept only takes a browser session. Target a browser explicitly so our own
// verified link does not open this activity again. The browser asks before joining.
private fun openJoin(context: Context, token: String): Boolean {
    val browser = BrowserSelector.select(context, AnyBrowserMatcher.INSTANCE) ?: return false
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$JOIN_BASE$token")).setPackage(browser.packageName))
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    }
}

// Retained across rotation only. No token goes into the saved state bundle.
internal class IncomingInvite : androidx.lifecycle.ViewModel() {
    var token: String? = null
}

class JoinActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = androidx.lifecycle.ViewModelProvider(this)[IncomingInvite::class.java]
        if (savedInstanceState == null) incoming.token = inviteToken(intent.dataString)
        val token = incoming.token
        intent = Intent()
        enableEdgeToEdge()
        val systemColours = DeviceAppearancePreferences(applicationContext).systemColours
        setContent {
            StiklingTheme(dynamicColor = systemColours) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
                    Page {
                        Title(stringResource(R.string.people_join))
                        JoinPreview(token, { openJoin(this@JoinActivity, it) }, { finish() })
                        SecondaryButton(stringResource(R.string.cancel), true, { finish() })
                    }
                }
            }
        }
    }
}

@Composable
internal fun JoinPreview(token: String?, open: (String) -> Boolean, close: () -> Unit) {
    var preview by remember { mutableStateOf<Preview?>(null) }
    var error by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(token, attempt) {
        error = 0
        try {
            preview = token?.let { previewInvite(Accounts.client, it) }
            if (preview == null) error = R.string.people_invalid
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = failure(e)
        }
    }
    if (error != 0) ErrorLine(stringResource(error))
    if (error == R.string.people_offline) SecondaryButton(stringResource(R.string.people_refresh), true, { attempt++ })
    val details = preview
    if (details == null) {
        if (error == 0) Muted(stringResource(R.string.people_wait))
        return
    }
    Heading(details.collection)
    details.by?.let { Body(stringResource(R.string.people_by, it)) }
    if (details.plants + details.cuttings > 0) Body(stringResource(R.string.people_counts, details.plants, details.cuttings))
    Body(roleLabel(details.role, details.manages))
    Muted(stringResource(R.string.people_browser))
    PrimaryButton(stringResource(R.string.people_continue), true, {
        if (token != null && open(token)) close() else error = R.string.people_no_browser
    })
}

@Composable
internal fun PasteInvitation() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var token by remember { mutableStateOf<String?>(null) }
    var invalid by remember { mutableStateOf(false) }
    if (token == null) {
        SecondaryButton(stringResource(R.string.people_paste), true, {
            val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
            token = inviteToken(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString())
            invalid = token == null
        })
        if (invalid) ErrorLine(stringResource(R.string.people_invalid))
    } else Panel {
        JoinPreview(token, { openJoin(context, it) }, { token = null })
        SecondaryButton(stringResource(R.string.cancel), true, { token = null })
    }
}
