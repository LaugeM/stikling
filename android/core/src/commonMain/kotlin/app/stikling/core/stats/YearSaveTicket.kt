package app.stikling.core.stats

/** The recoverable identity of an explicit save. The payload is in an app-private file, not saved state.
 * Only hashes and an opaque token are stashed; no photos, card words or account details.
 */
data class YearSaveTicket(val token: String, val name: String, val owner: String, val deck: String,
    val photos: String, val content: String, val length: Long) {
    fun matches(owner: String, deck: String, photos: String): Boolean =
        this.owner == owner && this.deck == deck && this.photos == photos

    fun saved(): ArrayList<String> = arrayListOf(token,name,owner,deck,photos,content,length.toString())

    companion object {
        private val tokenPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val namePattern = Regex("stikling-[0-9]{1,9}(?:-[a-z0-9-]+)?\\.(jpg|zip|mp4)")
        private val hash = Regex("[0-9a-f]{64}")
        fun restore(saved: List<String>?): YearSaveTicket? {
            if (saved?.size != 7) return null
            val length=saved[6].toLongOrNull() ?: return null
            if (length <= 0 || !tokenPattern.matches(saved[0]) || !namePattern.matches(saved[1]) ||
                (2..5).any { !hash.matches(saved[it]) }) return null
            return YearSaveTicket(saved[0],saved[1],saved[2],saved[3],saved[4],saved[5],length)
        }
    }
}
