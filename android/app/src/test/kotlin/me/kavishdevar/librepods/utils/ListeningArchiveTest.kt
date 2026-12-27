/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.UUID

class ListeningArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val history get() = folder.root.resolve("listening-history")
    private fun id(number: Int) = UUID(0, number.toLong()).toString()

    @Test fun savesEachEarVerbatimAndReplacesOnlyTheSameAttempt() {
        val archive = ListeningArchive(folder.root)
        val complete = "hz,status\n1000,complete\n"
        val interrupted = "hz,status\n2000,interrupted\n"
        archive.save(id(1), false, "earlier")
        archive.save(id(1), true, interrupted)
        ListeningArchive(folder.root).save(id(1), false, complete)

        assertEquals(complete, history.resolve("${id(1)}-left.csv").readText())
        assertEquals(interrupted, history.resolve("${id(1)}-right.csv").readText())
        assertEquals(2, history.listFiles()!!.size)
    }

    @Test fun keepsTwelveRecentEarAttemptsAcrossReopensAndClockChanges() {
        val archive = ListeningArchive(folder.root)
        archive.save(id(1), false, "1")
        assertTrue(history.listFiles()!!.single().setLastModified(System.currentTimeMillis() + 60_000))
        for (i in 2..12) archive.save(id(i), i % 2 == 0, i.toString())
        archive.save(id(1), false, "updated")
        ListeningArchive(folder.root).save(id(13), true, "13")
        val contents = history.listFiles()!!.map { it.readText() }
        assertEquals(12, contents.size)
        assertEquals((3..13).map { it.toString() }.toSet() + "updated", contents.toSet())
    }

    @Test fun clearIsIdempotentAndOnlyDeletesOwnedTranscriptsAndStagingFiles() {
        val archive = ListeningArchive(folder.root)
        assertFalse(archive.hasAttempts())
        archive.clear()
        assertFalse(history.exists())
        val original = folder.newFile("${id(1)}-left.csv").apply { writeText("original") }
        archive.save(id(1), false, "history")
        assertTrue(ListeningArchive(folder.root).hasAttempts())
        val other = history.resolve("other-left.csv").apply { writeText("other") }
        val pending = history.resolve("${id(2)}.pending").apply { writeText("partial") }
        val nested = history.resolve("${id(3)}-right.csv").apply { mkdir() }
        val child = nested.resolve("keep").apply { writeText("child") }
        archive.clear()
        archive.clear()

        assertFalse(archive.hasAttempts())
        assertFalse(history.resolve(original.name).exists())
        assertFalse(pending.exists())
        assertEquals("original", original.readText())
        assertEquals("other", other.readText())
        assertEquals("child", child.readText())
    }

    @Test fun leftoverStagingFileAloneStillOffersClearHistory() {
        val archive = ListeningArchive(folder.root)
        assertTrue(history.mkdir())
        history.resolve("${id(1)}.pending").writeText("partial")
        assertTrue(archive.hasAttempts())
        archive.clear()
        assertFalse(archive.hasAttempts())
    }

    @Test fun invalidIdsCannotSelectAPath() {
        val archive = ListeningArchive(folder.root)
        for (invalid in listOf("../${id(1)}", "..\\${id(1)}", "1-1-1-1-1", "")) {
            assertThrows(IllegalArgumentException::class.java) { archive.save(invalid, false, "data") }
        }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun failedReplacementReportsIoErrorAndRemovesPendingData() {
        val archive = ListeningArchive(folder.root)
        archive.save(id(1), false, "previous")
        val blocked = history.resolve("${id(2)}-left.csv").apply { mkdir() }
        val partial = history.resolve("${id(3)}.pending").apply { writeText("partial") }
        assertThrows(IOException::class.java) { archive.save(id(2), false, "new") }
        assertFalse(partial.exists())
        assertTrue(blocked.isDirectory)
        assertEquals("previous", history.resolve("${id(1)}-left.csv").readText())
        assertEquals(2, history.listFiles()!!.size)
    }
}
