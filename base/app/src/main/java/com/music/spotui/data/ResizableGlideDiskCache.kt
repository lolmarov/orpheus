package com.music.spotui.data

import com.bumptech.glide.disklrucache.DiskLruCache
import com.bumptech.glide.load.Key
import com.bumptech.glide.load.engine.cache.DiskCache
import com.bumptech.glide.load.engine.cache.SafeKeyGenerator
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runtime-resizable Glide [DiskCache] backed directly by Glide's own [DiskLruCache] in the
 * standard `image_manager_disk_cache` directory. Supports dynamic `setMaxSize` + `flush` and
 * free-space write gating without clearing cached reads or restarting the app.
 */
internal class ResizableGlideDiskCache(
    private val directory: File,
    initialMaxBytes: Long,
    private val writeAllowed: () -> Boolean = { true },
) : DiskCache {
    private val safeKeyGenerator = SafeKeyGenerator()
    private val keyLocks = HashMap<String, ReentrantLock>()
    private val locksGuard = Any()
    @Volatile private var maxBytes: Long = initialMaxBytes.coerceAtLeast(1L)
    @Volatile private var delegate: DiskLruCache? = null

    @Synchronized
    private fun open(): DiskLruCache {
        delegate?.let { return it }
        directory.mkdirs()
        return DiskLruCache.open(directory, APP_VERSION, VALUE_COUNT, maxBytes).also { delegate = it }
    }

    override fun get(key: Key): File? {
        val safeKey = safeKeyGenerator.getSafeKey(key)
        return runCatching { open().get(safeKey)?.getFile(0) }.getOrNull()
    }

    override fun put(key: Key, writer: DiskCache.Writer) {
        if (!writeAllowed() || maxBytes <= 1L) return
        val safeKey = safeKeyGenerator.getSafeKey(key)
        val lock = synchronized(locksGuard) { keyLocks.getOrPut(safeKey) { ReentrantLock() } }
        lock.withLock {
            runCatching {
                val cache = open()
                if (cache.get(safeKey) != null) return@runCatching
                val editor = cache.edit(safeKey) ?: return@runCatching
                try {
                    val file = editor.getFile(0)
                    if (writer.write(file)) {
                        editor.commit()
                    }
                } finally {
                    editor.abortUnlessCommitted()
                }
            }
        }
    }

    override fun delete(key: Key) {
        val safeKey = safeKeyGenerator.getSafeKey(key)
        runCatching { open().remove(safeKey) }
    }

    @Synchronized
    override fun clear() {
        runCatching {
            delegate?.delete()
            delegate = null
            if (directory.exists()) directory.mkdirs()
        }
    }

    /** Adjusts the disk quota safely at runtime (triggers LRU eviction on Glide's executor). */
    @Synchronized
    fun resize(newMaxBytes: Long) {
        maxBytes = newMaxBytes.coerceAtLeast(1L)
        val cache = delegate ?: return
        runCatching {
            cache.maxSize = maxBytes
            cache.flush()
        }
    }

    @Synchronized
    fun sizeBytes(): Long = runCatching { open().size() }.getOrDefault(0L)

    companion object {
        private const val APP_VERSION = 1
        private const val VALUE_COUNT = 1
    }
}
