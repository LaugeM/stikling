package app.stikling

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.problems.Heading
import app.stikling.problems.Muted

private const val Repository = "https://github.com/LaugeM/stikling"
private const val NewIssue = "$Repository/issues/new"
private const val TranslatingGuide = "$Repository/blob/main/docs/dev/translating.md"

/** The same GitHub form the web app's Write to me sheet opens, with the same line of versions in it and nothing from the collection. */
internal class FeedbackQuestion(question: String?) {
    val subject = question?.trim()?.takeIf { it.isNotEmpty() }
    private val title = subject?.let { "&title=${Uri.encode(it)}" }.orEmpty()
    private val about = subject?.let { "About \"$it\": " }.orEmpty()
    fun bug(versions: String) = "$NewIssue?template=bug_report.yml$title&what=${Uri.encode(about)}&device=${Uri.encode(versions)}"
    fun idea(versions: String) = "$NewIssue?template=feature_request.yml$title&what=${Uri.encode(about + "\n\n" + versions)}"
}

/** Only a question already printed in Help goes into a draft, never any collection text. */
@Composable
internal fun HelpFeedback(@StringRes label: Int, question: String? = null) {
    var open by rememberSaveable(question) { mutableStateOf(false) }
    OutlineButton(stringResource(label), { open = true })
    if (open) WriteToMeSheet(question) { open = false }
}

/** The Write to me, source code and translation rows at the end of the help rows on More, like the web app's About part of Settings. */
@Composable
internal fun WriteToMeRows() {
    var open by rememberSaveable { mutableStateOf(false) }
    HelpRow(R.string.write_to_me, { open = true }, R.string.write_to_me_detail)
    BrowserRow(R.string.write_to_me_source, Repository, R.string.write_to_me_source_detail)
    BrowserRow(R.string.write_to_me_translate, TranslatingGuide)
    if (open) WriteToMeSheet { open = false }
}

/** Like the web app's sheet: the app sends nothing by itself, each choice opens a page or a mail draft the person reads first. */
@Composable
private fun WriteToMeSheet(question: String? = null, close: () -> Unit) {
    val context = LocalContext.current
    val versions = context.versions()
    val draft = FeedbackQuestion(question)
    val subject = draft.subject ?: stringResource(R.string.app_name)
    var noEmail by rememberSaveable { mutableStateOf(false) }
    FormSheet(close) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Heading(stringResource(R.string.write_to_me))
            SheetWebRow(R.string.write_to_me_broken, R.string.write_to_me_broken_detail, draft.bug(versions))
            SheetWebRow(R.string.write_to_me_idea, R.string.write_to_me_idea_detail, draft.idea(versions))
            HelpRow(R.string.write_to_me_email, {
                noEmail = !context.tryToOpen(reportDraft(subject, "", versions))
            }, R.string.write_to_me_email_detail)
            if (noEmail) HelpMessage(stringResource(R.string.write_to_me_no_email, SupportEmail))
            Muted(stringResource(R.string.write_to_me_note))
        }
    }
}

/** A choice that opens a GitHub form in the browser. With no browser, the message shows where the forms are, not the long prefilled address. */
@Composable
private fun SheetWebRow(@StringRes title: Int, @StringRes hint: Int, url: String) {
    val context = LocalContext.current
    var failed by rememberSaveable(url) { mutableStateOf(false) }
    HelpRow(title, { failed = !context.tryToOpen(browserLink(url)) }, hint)
    if (failed) HelpMessage(stringResource(R.string.more_no_browser, NewIssue))
}
