package app.stikling.core.storage

/**
 * The spaces of the device's main collection, like the web app's main database (`stikling`).
 * Records made before anyone signs in live here, so the app works with no account.
 * Signed-in collections use separate spaces. Neither id is a GUID, so neither can meet
 * a collection or person id from the server.
 */
object MainSpaces {
    /** The main collection's records. */
    val collection = RecordSpace(RecordOwner.Collection, "main")

    /** The personal settings kept on this device before a sign-in. */
    val person = RecordSpace(RecordOwner.Person, "main")
}
