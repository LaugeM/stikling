package app.stikling.imports

import app.stikling.core.imports.ImportKind
import app.stikling.moving.TransferDraft
import java.io.File

/** The last result stays recoverable even without the old activity bundle. Only local, private files. */
internal fun importReceiptStore(root: File, owner: String, kind: ImportKind, oldToken: String): ImportCheckpoint {
    val label = owner + kind.name
    val token = importReceiptToken(owner, kind)
    return ImportCheckpoint(
        TransferDraft(File(root, "import-receipts"), token, label),
        TransferDraft(root, oldToken, label),
    )
}
