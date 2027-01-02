package app.stikling

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

private const val WebAppUrl = "https://stikling.app"
private const val DeletionPage = "https://stikling.app/deletion"
internal const val SupportEmail = "support@stikling.app"

internal fun browserLink(url: String) =
    Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)

private fun deletionInstructions() = browserLink(DeletionPage)

/** The versions a problem is hard to understand without, like the web app's email draft has. Nothing about the phone. */
internal fun Context.versions(): String {
    val version = packageManager.getPackageInfo(packageName, 0).versionName
    val code = BuildConfig.VERSION_CODE
    return "Android ${Build.VERSION.RELEASE} · Stikling $version ($code) · ${resources.configuration.locales[0].language}"
}

internal fun reportDraft(subject: String, description: String, versions: String): Intent {
    val body = Uri.encode("$description\n\n$versions".replace(Regex("\\r\\n|\\r|\\n"), "\r\n"))
    return Intent(Intent.ACTION_SENDTO, "mailto:$SupportEmail?subject=${Uri.encode(subject)}&body=$body".toUri())
}

internal fun Context.tryToOpen(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

@Composable
internal fun MoreHelpRows(onOpen: (MoreDestination) -> Unit, signedIn: Boolean = false) {
    val context = LocalContext.current
    var noWebBrowser by rememberSaveable { mutableStateOf(false) }
    var noBrowser by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(signedIn) { if (!signedIn) noWebBrowser = false }
    if (signedIn) {
        HelpRow(R.string.more_web_app, { noWebBrowser = !context.tryToOpen(browserLink(WebAppUrl)) }, R.string.more_web_app_hint)
        if (noWebBrowser) HelpMessage(stringResource(R.string.more_no_browser, WebAppUrl))
    }
    HelpRow(R.string.more_migrate, { onOpen(MoreDestination.Migration) })
    HelpRow(R.string.more_report, { onOpen(MoreDestination.Report) })
    BrowserRow(R.string.more_privacy, "$WebAppUrl/privacy")
    HelpRow(R.string.more_delete, { noBrowser = !context.tryToOpen(deletionInstructions()) }, R.string.more_delete_hint)
    if (noBrowser) HelpMessage(stringResource(R.string.more_no_browser, DeletionPage))
    WriteToMeRows()
}

@Composable
internal fun BrowserRow(@StringRes title: Int, url: String, @StringRes hint: Int? = null) {
    val context = LocalContext.current
    var failed by rememberSaveable(url) { mutableStateOf(false) }
    HelpRow(title, { failed = !context.tryToOpen(browserLink(url)) }, hint)
    if (failed) HelpMessage(stringResource(R.string.more_no_browser, url))
}

/** A row on the More page. */
@Composable
internal fun HelpRow(@StringRes title: Int, click: () -> Unit, @StringRes hint: Int? = null) {
    ListItem(
        modifier = Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = click),
        supportingContent = hint?.let { { Text(stringResource(it)) } },
    ) { Text(stringResource(title), style = MaterialTheme.typography.titleMedium) }
}

@Composable
internal fun ReportProblemPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var description by rememberSaveable { mutableStateOf("") }
    var noEmail by rememberSaveable { mutableStateOf(false) }
    val subject = stringResource(R.string.more_mail_subject)
    SettingsPage {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.back)) }
        SettingsTitle(R.string.more_report)
        Text(stringResource(R.string.more_report_hint))
        OutlinedTextField(
            value = description,
            onValueChange = { description = it },
            label = { Text(stringResource(R.string.more_description)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
        )
        Text(stringResource(R.string.more_draft_hint, SupportEmail))
        Button(
            modifier = Modifier.heightIn(min = 48.dp),
            enabled = description.isNotBlank(),
            onClick = { noEmail = !context.tryToOpen(reportDraft(subject, description, context.versions())) },
        ) { Text(stringResource(R.string.more_open_draft)) }
        if (noEmail) HelpMessage(stringResource(R.string.more_no_email, SupportEmail))
    }
}

@Composable
internal fun HelpMessage(message: String) {
    val requester = remember { BringIntoViewRequester() }
    Text(message, Modifier.bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite })
    LaunchedEffect(requester) { requester.bringIntoView() }
}

@Composable
internal fun MigrationGuide(onBack: () -> Unit) {
    SettingsPage {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.back)) }
        SettingsTitle(R.string.more_migrate)
        Text(stringResource(R.string.more_guide_intro))
        GuideHeading(R.string.more_guide_account)
        Text(stringResource(R.string.more_guide_sync_web))
        Text(stringResource(R.string.more_guide_sync_phone))
        Text(stringResource(R.string.more_guide_collection))
        GuideHeading(R.string.more_guide_local)
        Text(stringResource(R.string.more_guide_backup))
        Text(stringResource(R.string.more_guide_save))
        Text(stringResource(R.string.more_guide_restore))
        Text(stringResource(R.string.more_guide_confirm))
        GuideHeading(R.string.more_guide_check)
        Text(stringResource(R.string.more_guide_compare))
    }
}

@Composable
private fun GuideHeading(@StringRes title: Int) {
    Text(
        stringResource(title), Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
