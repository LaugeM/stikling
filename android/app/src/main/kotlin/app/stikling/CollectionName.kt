package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import app.stikling.core.sync.CollectionLabel
import app.stikling.core.sync.CollectionLabelKind
import app.stikling.core.sync.Membership
import app.stikling.core.sync.collectionLabel
import app.stikling.core.sync.possessive

/**
 * What a collection is called on screen, as on the web: one still called by the server's default is
 * "Your plants" or "Anna's plants". Renaming starts from the name itself.
 */
@Composable
internal fun collectionName(name: String, isOwner: Boolean, ownerName: String?): String =
    collectionName(collectionLabel(name, isOwner, ownerName))

@Composable
internal fun collectionName(member: Membership): String = collectionName(member.name, member.isOwner, member.ownerName)

@Composable
internal fun collectionName(label: CollectionLabel): String = when (label.kind) {
    CollectionLabelKind.Named -> label.text
    CollectionLabelKind.Yours -> stringResource(R.string.collection_yours)
    CollectionLabelKind.Owners -> stringResource(
        R.string.collection_owners, possessive(label.text, LocalConfiguration.current.locales[0].language),
    )
}
