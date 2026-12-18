package com.music.spotui.data.offline

import android.content.Context
import app.myspoti.host.android.Logbook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Downloads belong to the Spotify account that made them. The downloads folder (`offline/`: songs,
 * episodes, lists, queues) is stamped with its account; on sign-out it is put aside under that
 * account (`offline-accounts/<key>/`) and the next account starts with none. Signing in again
 * brings that account's own folder back. Nothing is deleted: a phone shared by two accounts keeps
 * both sets, each seen only by its own account. Downloads made before the stamp existed go to the
 * first account seen signed in.
 */
object OfflineAccounts {
    private const val OWNER = "owner"
    private val lock = Mutex()

    enum class ClaimResult { READY, NOT_CLEARED, NOT_BROUGHT_BACK }

    @Volatile var isBlocked: Boolean = false
        private set
    @Volatile var confirmedOwnerKey: String? = null
        private set
    @Volatile var lastClaimResult: ClaimResult = ClaimResult.READY
        private set

    internal var renameDirForTests: ((from: File, to: File) -> Boolean)? = null

    internal fun resetForTests() {
        isBlocked = false
        confirmedOwnerKey = null
        lastClaimResult = ClaimResult.READY
        renameDirForTests = null
    }

    fun needsConfirmationOrRetry(userId: String): Boolean =
        isBlocked || confirmedOwnerKey != keyOf(userId)

    private fun live(context: Context) = File(context.filesDir, "offline")
    private fun parked(context: Context, key: String) = File(context.filesDir, "offline-accounts/$key")
    private fun ownerOf(dir: File): String? = File(dir, OWNER).takeIf { it.isFile }?.readText()?.trim()?.ifBlank { null }

    /** A stable, opaque folder name for a Spotify user id (the id itself is not written down). */
    internal fun keyOf(userId: String): String =
        MessageDigest.getInstance("SHA-256").digest(userId.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    /** Signing out: this account's downloads go aside; [userId] names them when the folder has no stamp yet. */
    suspend fun park(context: Context, userId: String?) = lock.withLock {
        val dir = live(context)
        val owner = ownerOf(dir) ?: userId?.let(::keyOf)
        if (owner == null && !hasDownloads(dir)) {
            isBlocked = false
            confirmedOwnerKey = null
            lastClaimResult = ClaimResult.READY
            return@withLock
        }
        // Whose they are is unknown (never signed in online since): kept aside, never given to anyone.
        val key = owner ?: "unclaimed-${System.currentTimeMillis()}"
        stopDownloads(dir)
        val moved = withContext(Dispatchers.IO) { OfflineStore.moving { putAside(dir, parked(context, key)) } }
        if (!moved) {
            // Still in place and still stamped with their account: block reads/writes until transfer succeeds.
            isBlocked = true
            confirmedOwnerKey = null
            lastClaimResult = ClaimResult.NOT_CLEARED
            isolateBlockedStore(context)
            Logbook.log("offline: downloads not put aside for sign-out; reads/writes blocked")
            return@withLock
        }
        isBlocked = false
        confirmedOwnerKey = null
        lastClaimResult = ClaimResult.READY
        reopen(context)
        Logbook.log("offline: downloads put aside for sign-out")
    }

    /** [userId] is signed in: its downloads are the ones shown; downloads with no stamp yet become its own. */
    suspend fun claim(context: Context, userId: String): ClaimResult = lock.withLock {
        val key = keyOf(userId)
        val dir = live(context)
        val owner = ownerOf(dir)
        if (owner == key) {
            val needsReopen = isBlocked || runCatching { OfflineStore.audioDir.parentFile != dir }.getOrDefault(false)
            isBlocked = false
            confirmedOwnerKey = key
            lastClaimResult = ClaimResult.READY
            if (needsReopen) {
                reopen(context)
                OfflineDownloader.resumePending()
                PodcastDownloader.resumePending()
            }
            return@withLock ClaimResult.READY
        }
        if (owner == null && hasDownloads(dir) && !parked(context, key).isDirectory) {
            stamp(dir, key)
            val needsReopen = isBlocked || runCatching { OfflineStore.audioDir.parentFile != dir }.getOrDefault(false)
            isBlocked = false
            confirmedOwnerKey = key
            lastClaimResult = ClaimResult.READY
            if (needsReopen) {
                reopen(context)
                OfflineDownloader.resumePending()
                PodcastDownloader.resumePending()
            }
            return@withLock ClaimResult.READY
        }
        // Another account's downloads are in place (a sign-out that could not put them aside), or none.
        stopDownloads(dir)
        val ready = withContext(Dispatchers.IO) { OfflineStore.moving { swap(context, dir, owner, key) } }
        if (ready != Claimed.READY) {
            val result = if (ready == Claimed.NOT_CLEARED) ClaimResult.NOT_CLEARED else ClaimResult.NOT_BROUGHT_BACK
            isBlocked = true
            confirmedOwnerKey = null
            lastClaimResult = result
            isolateBlockedStore(context)
            Logbook.log(
                if (ready == Claimed.NOT_CLEARED) "offline: the other account's downloads could not be put aside; reads/writes blocked"
                else "offline: this account's downloads could not be brought back; reads/writes blocked until retry succeeds"
            )
            return@withLock result
        }
        isBlocked = false
        confirmedOwnerKey = key
        lastClaimResult = ClaimResult.READY
        reopen(context)
        // Its queues came back with its folder: they go on where they stopped.
        OfflineDownloader.resumePending()
        PodcastDownloader.resumePending()
        Logbook.log("offline: this account's downloads in place (${OfflineStore.tracks.size} songs)")
        ClaimResult.READY
    }

    private enum class Claimed { READY, NOT_CLEARED, NOT_BROUGHT_BACK }

    /** The downloads of [owner] (or none) in [dir] go aside, and those of [key] come back in their place. */
    private fun swap(context: Context, dir: File, owner: String?, key: String): Claimed {
        // This account's stamp only goes on an emptied folder or its own: downloads that could not
        // be moved keep their own account's stamp, never this one.
        val cleared = when {
            owner != null -> putAside(dir, parked(context, owner))
            hasDownloads(dir) -> putAside(dir, parked(context, "unclaimed-${System.currentTimeMillis()}"))
            else -> !dir.exists() || dir.deleteRecursively()
        }
        if (!cleared) return Claimed.NOT_CLEARED
        val back = parked(context, key)
        // Not stamped when its own folder did not come back: an empty folder with its stamp would
        // read as its downloads in place, and the folder put aside would never be tried again.
        if (back.isDirectory && !(renameDir(back, dir) && dir.isDirectory)) return Claimed.NOT_BROUGHT_BACK
        stamp(dir, key)
        return Claimed.READY
    }

    private fun renameDir(from: File, to: File): Boolean =
        renameDirForTests?.invoke(from, to) ?: from.renameTo(to)

    /**
     * Moves [dir] to [to]. A folder already there (left by an earlier sign-out that went wrong) is
     * kept under another name rather than deleted. False when the move failed: [dir] is untouched.
     */
    private fun putAside(dir: File, to: File): Boolean {
        to.parentFile?.mkdirs()
        if (to.exists() && !renameDir(to, File(to.parentFile, "${to.name}-${System.currentTimeMillis()}"))) return false
        return renameDir(dir, to)
    }

    private fun stamp(dir: File, key: String) {
        dir.mkdirs()
        runCatching { com.music.spotui.data.writeTextSafely(File(dir, OWNER), key) }
    }

    private fun hasDownloads(dir: File): Boolean =
        File(dir, "index.json").length() > 2 || File(dir, "collections.json").length() > 2 ||
            File(dir, "pending.json").length() > 2 || File(dir, "podcasts-pending.json").length() > 2 ||
            // Songs whose index was lost (only the older copy, or none, could be read) are downloads too.
            File(dir, "audio").list()?.isNotEmpty() == true || File(dir, "recovered").exists()

    /** Running downloads stop; the queues on disk are kept as they were, so they resume with their account. */
    private suspend fun stopDownloads(dir: File) {
        val queues = listOf(File(dir, "pending.json"), File(dir, "podcasts-pending.json"))
        val saved = withContext(Dispatchers.IO) { queues.map { f -> f to f.takeIf { it.isFile }?.readText() } }
        OfflineDownloader.forgetSession()
        PodcastDownloader.forgetSession()
        withContext(Dispatchers.IO) { saved.forEach { (f, text) -> if (text != null) runCatching { f.writeText(text) } } }
    }

    private suspend fun isolateBlockedStore(context: Context) = withContext(Dispatchers.Main) {
        OfflineStore.clearStatus()
        OfflineStore.notAnswering.clear()
        val quarantine = File(context.filesDir, "offline-blocked").apply { mkdirs() }
        OfflineStore.load(quarantine)
        OfflineCollections.clearInMemoryState()
    }

    private suspend fun reopen(context: Context) = withContext(Dispatchers.Main) {
        OfflineStore.reopen(context)
        OfflineCollections.reopen()
    }
}
