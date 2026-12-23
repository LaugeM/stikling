package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key

/**
 * A page of one account and collection, which starts over when they or the role change. Compose names what the
 * page keeps with rememberSaveable from the key's hash. A login and a role hash differently in every process,
 * so the key is a text.
 */
@Composable
internal fun RecordsPage(active: ActiveRecords, content: @Composable () -> Unit) {
    key(listOf(active.login != null, active.personId, active.collectionId, active.role?.name).joinToString("|")) {
        content()
    }
}
