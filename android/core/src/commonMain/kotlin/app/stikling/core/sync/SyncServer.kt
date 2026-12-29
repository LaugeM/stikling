package app.stikling.core.sync

import kotlinx.serialization.Serializable

interface SyncServer {
    suspend fun getMe(): Me
    suspend fun pull(collectionId: String, after: Long): PullResponse
    suspend fun push(collectionId: String, records: List<SyncRecord>): PushResponse
    suspend fun getSettings(): String?

    /** The settings the server kept, or null if it refused this change. */
    suspend fun putSettings(settings: String, first: Boolean = false): String?
}

data class SyncRecord(val kind: String, val data: String, val createdBy: String? = null)

data class PullResponse(
    val records: List<SyncRecord>,
    val next: Long,
    val more: Boolean,
    val startOver: Boolean = false,
)

data class RefusedRecord(val index: Int, val reason: String)
data class PushResponse(val newer: List<SyncRecord>, val refused: List<RefusedRecord>)

data class Me(val personId: String, val collections: List<Membership>, val name: String? = null)

@Serializable
data class Membership(
    val id: String,
    val name: String,
    val role: CollectionRole,
    val managesPeople: Boolean = false,
    val isOwner: Boolean = false,
    val ownerName: String? = null,
    val gone: Boolean = false,
)

/** CollectionRegistry.Merge keeps the stored main while it is still in /me. */
fun mainCollection(mine: List<Membership>, storedMain: String?): Membership? =
    mine.firstOrNull { it.id == storedMain } ?: mine.firstOrNull { it.isOwner } ?: mine.firstOrNull()

@Serializable
data class CollectionDirectory(val personId: String, val collections: List<Membership>, val name: String? = null)

data class SyncState(val cursor: Long, val kinds: String)
data class SyncResult(
    val received: Int,
    val sent: Int,
    val refused: Int,
    /** Changes kept for a later sync because the current role could not send them. */
    val blocked: Int = 0,
    /** What moved of photo images and files, or null when they didn't sync. */
    val media: MediaSyncResult? = null,
    /** True when paging could not finish. The next run tries again. */
    val more: Boolean = false,
)
