/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import me.kavishdevar.librepods.core.devices.HearingBackup
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HearingBackupStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = "ab".repeat(32)
    private val second = "cd".repeat(32)
    private val sample = backup(first, 5f)
    private fun store() = HearingBackupStore(folder.root)
    private fun files() = folder.root.listFiles()!!.filter { it.extension == "bin" }

    private fun backup(pair: String, threshold: Float) = ByteBuffer.allocate(409).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(1).put(pair.hexToByteArray())
        put(byteArrayOf(2, 2, 0x60, 0)).putFloat(threshold).put(ByteArray(96))
        put(ByteArray(104))
        put("0400040009002c01020000".hexToByteArray())
        put("0400040009003302000000".hexToByteArray())
        put("040004005300840002000202".hexToByteArray()).put(ByteArray(128))
        put(ByteArray(6))
    }.array()

    @Test fun firstImportPreservesTheOriginalAndLaterImportsOnlyReplaceThePreviousSnapshot() {
        val original = backup(first, -4f)
        val recent = backup(first, 9f)
        store().saveBeforeImport(first, original)
        assertArrayEquals(original, store().load(first))
        assertArrayEquals(original, store().load(first, beforeImport = true))
        assertNull(store().load(second, beforeImport = true))
        store().saveBeforeImport(first, recent, original)
        store().saveBeforeImport(first, recent, recent)
        assertArrayEquals(original, store().load(first))
        val restored = requireNotNull(HearingBackup.decode(first, store().load(first, beforeImport = true)!!))
        assertArrayEquals(recent, restored.encode())
        assertEquals(2, folder.root.listFiles()!!.size)
    }

    @Test fun staleReviewOrConfirmationCannotReplaceANewerUndoSnapshot() {
        val original = backup(first, -4f)
        val newer = backup(first, 9f)
        val stale = backup(first, 12f)
        store().saveBeforeImport(first, original)
        val reviewed = store().load(first, beforeImport = true)
        store().saveBeforeImport(first, newer, reviewed)
        assertThrows(IllegalStateException::class.java) { store().saveBeforeImport(first, stale) }
        assertThrows(IllegalStateException::class.java) { store().saveBeforeImport(first, stale, reviewed) }
        assertArrayEquals(newer, store().load(first, beforeImport = true))
        assertArrayEquals(original, store().load(first))
    }

    @Test fun manualOriginalAndPreImportSnapshotStayIndependentAndPairBound() {
        val original = backup(first, 10f)
        val recent = backup(first, 7f)
        store().saveNew(first, original)
        store().saveBeforeImport(first, recent)
        assertThrows(IllegalArgumentException::class.java) { store().saveBeforeImport(second, recent) }
        assertThrows(IllegalArgumentException::class.java) { store().saveBeforeImport(first, ByteArray(409)) }
        assertNull(store().load(second))
        assertNull(store().load(second, beforeImport = true))
        assertArrayEquals(original, store().load(first))
        assertArrayEquals(recent, store().load(first, beforeImport = true))
    }

    @Test fun invalidManualBackupCannotOccupyTheOriginalSlot() {
        for (invalid in listOf(backup(second, 4f), ByteArray(409), backup(first, Float.NaN))) {
            assertThrows(IllegalArgumentException::class.java) { store().saveNew(first, invalid) }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
        store().saveNew(first, sample)
        assertArrayEquals(sample, store().load(first))
    }

    @Test fun missingOriginalDoesNotLetAnImportReplaceTheOnlyRemainingSnapshot() {
        store().saveBeforeImport(first, sample)
        assertTrue(files().single { it.name == "hearing-original-$first.bin" }.delete())
        val reviewed = store().load(first, beforeImport = true)
        assertThrows(IllegalStateException::class.java) {
            store().saveBeforeImport(first, backup(first, 8f), reviewed)
        }
        assertNull(store().load(first))
        assertArrayEquals(sample, store().load(first, beforeImport = true))
    }

    @Test fun mismatchedOriginalBlocksAnImportEvenWithAValidChecksum() {
        val other = backup(second, 4f)
        val live = backup(first, 10f)
        store().saveNew(second, other)
        files().single().copyTo(folder.root.resolve("hearing-original-$first.bin"))
        assertThrows(IllegalStateException::class.java) { store().saveBeforeImport(first, live) }
        assertArrayEquals(other, store().load(first))
        assertNull(store().load(first, beforeImport = true))
    }

    @Test fun previousSnapshotWithWrongPairOrBrokenChecksumIsNeverReplaced() {
        val original = backup(first, 9f)
        store().saveBeforeImport(first, original)
        store().saveNew(second, backup(second, 4f))
        val snapshot = files().single { it.name == "hearing-before-import-$first.bin" }
        val wrongPair = files().single { it.name == "hearing-original-$second.bin" }.readBytes()
        val corrupt = snapshot.readBytes().apply { this[0]++ }
        for (invalid in listOf(wrongPair, corrupt)) {
            snapshot.writeBytes(invalid)
            assertThrows(IllegalStateException::class.java) {
                store().saveBeforeImport(first, backup(first, 8f), invalid.copyOf(409))
            }
            assertArrayEquals(invalid, snapshot.readBytes())
            assertArrayEquals(original, store().load(first))
        }
    }

    @Test fun onePlainFilePerPairCanBeReadAfterReopening() {
        assertNull(store().load(first))
        store().saveNew(first, sample)
        val file = folder.root.listFiles()!!.single()
        val bytes = file.readBytes()
        assertEquals(sample.size + 4, bytes.size)
        assertArrayEquals(sample, bytes.copyOf(sample.size))
        assertEquals(CRC32().apply { update(sample) }.value.toInt(), ByteBuffer.wrap(bytes, sample.size, 4).int)
        assertArrayEquals(sample, store().load(first))
        assertThrows(IllegalStateException::class.java) { store().saveNew(first, backup(first, 8f)) }
        assertArrayEquals(bytes, file.readBytes())
        assertNull(store().load(second))
        val other = backup(second, 8f)
        store().saveNew(second, other)
        assertArrayEquals(other, store().load(second))
        assertArrayEquals(sample, store().load(first))
    }

    @Test fun damagedFilesAreNeitherAbsentNorReplaceable() {
        store().saveNew(first, sample)
        val original = files().single()
        val bytes = original.readBytes()
        for (invalid in listOf(
            byteArrayOf(), bytes.copyOf(2), bytes.copyOf(bytes.size - 1), bytes + 0.toByte(),
            bytes.copyOf().apply { this[0]++ }, bytes.copyOf().apply { this[lastIndex]++ },
        )) {
            original.writeBytes(invalid)
            assertThrows(Exception::class.java) { store().load(first) }
            assertThrows(IllegalStateException::class.java) { store().saveNew(first, sample) }
            assertArrayEquals(invalid, original.readBytes())
        }
    }

    @Test fun badPairOrInvalidSizeLeavesNoFile() {
        for (invalid in listOf("", "../bad", "ab".repeat(33), "g".repeat(64))) {
            assertThrows(IllegalArgumentException::class.java) { store().load(invalid) }
            assertThrows(IllegalArgumentException::class.java) { store().saveNew(invalid, sample) }
        }
        for (size in listOf(0, 4097))
            assertThrows(IllegalArgumentException::class.java) { store().saveNew(first, ByteArray(size)) }
        assertTrue(files().isEmpty())
    }

    @Test fun twoWritersCannotPublishDifferentOriginals() {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val attempts = listOf(sample, backup(first, 8f)).map { candidate ->
                pool.submit<ByteArray?> {
                    start.await()
                    try {
                        store().saveNew(first, candidate)
                        candidate
                    } catch (_: IllegalStateException) { null }
                }
            }
            start.countDown()
            val winner = attempts.mapNotNull { it.get(10, TimeUnit.SECONDS) }.single()
            assertArrayEquals(winner, store().load(first))
            assertEquals(1, folder.root.listFiles()!!.size)
        } finally {
            pool.shutdownNow()
        }
    }
}
