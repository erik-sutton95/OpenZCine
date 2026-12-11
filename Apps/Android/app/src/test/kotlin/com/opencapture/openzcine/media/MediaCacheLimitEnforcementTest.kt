package com.opencapture.openzcine.media

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #441: the media cache keeps to the operator's limit as clips download. */
class MediaCacheLimitEnforcementTest {
    @Test
    fun `a new download makes room by removing the clip used longest ago`() = withStore { store ->
        store.limitBytes = { 10 }
        val old = completed(store, "OLD.MOV", 4, ageMillis = 3_000)
        val recent = completed(store, "RECENT.MOV", 4, ageMillis = 1_000)

        val incoming = store.openEntry("camera", identity("NEW.MOV"), 4)

        assertFalse(Files.exists(old), "8 cached + 4 incoming exceeds 10: the oldest clip goes")
        assertTrue(Files.exists(recent))
        assertEquals(MediaCacheState.ACTIVE, incoming.state)
    }

    @Test
    fun `nothing is removed while a delivery run reads the cache or without a limit`() = withStore { store ->
        val old = completed(store, "OLD.MOV", 4, ageMillis = 3_000)
        completed(store, "RECENT.MOV", 4, ageMillis = 1_000)

        assertNull(store.enforceLimit(incomingBytes = 4), "no limit set")
        store.limitBytes = { 4 }
        store.evictionAllowed = { false }
        store.openEntry("camera", identity("NEW.MOV"), 4)
        assertTrue(Files.exists(old), "an export or share run holds eviction")

        store.evictionAllowed = { true }
        assertEquals(1, store.enforceLimit()?.removedCompleteEntryCount, "a lower limit evicts at once")
        assertFalse(Files.exists(old))
    }

    @Test
    fun `reopening a cached clip removes nothing`() = withStore { store ->
        store.limitBytes = { 8 }
        val old = completed(store, "OLD.MOV", 4, ageMillis = 3_000)
        completed(store, "RECENT.MOV", 4, ageMillis = 1_000)

        store.openEntry("camera", identity("RECENT.MOV"), 4)

        assertTrue(Files.exists(old), "a complete entry needs no room")
    }

    private fun completed(store: MediaCacheStore, filename: String, length: Int, ageMillis: Long): Path {
        val entry = store.openEntry("camera", identity(filename), length.toLong())
        entry.append(0, ByteArray(length) { 1 })
        entry.complete()
        Files.setLastModifiedTime(entry.finalPath, FileTime.fromMillis(System.currentTimeMillis() - ageMillis))
        return entry.finalPath
    }

    private fun identity(filename: String) = MediaCacheObjectIdentity(
        storageId = 1, handle = filename.hashCode().toLong(), captureDate = "20261201T120000", filename = filename)

    private fun withStore(block: (MediaCacheStore) -> Unit) {
        val root = createTempDirectory("openzcine-cache-limit")
        try {
            block(MediaCacheStore(root))
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
    }
}
