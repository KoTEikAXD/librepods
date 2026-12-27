/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.util.UUID

/** Private trial transcripts under noBackupFilesDir. Each ear counts as one attempt. */
internal class ListeningArchive(root: File) {
    private val directory = root.resolve("listening-history")

    fun hasAttempts(): Boolean = synchronized(lock) {
        Files.exists(directory.toPath(), NOFOLLOW_LINKS) && entries().isNotEmpty()
    }

    fun save(id: String, right: Boolean, csv: String) {
        require(attemptId.matches(id))
        val side = if (right) "right" else "left"
        val target = directory.resolve("$id-$side.csv")
        synchronized(lock) {
            Files.createDirectories(directory.toPath())
            val (pending, saved) = entries().partition { it.extension == "pending" }
            pending.forEach { Files.delete(it.toPath()) }
            val previous = saved.filter { it != target }.sortedByDescending { it.lastModified() }
            val temp = Files.createFile(directory.resolve("${UUID.randomUUID()}.pending").toPath())
            try {
                Files.write(temp, csv.toByteArray())
                // Keep save order even when writes share a timestamp or the clock moves back.
                val latest = previous.firstOrNull()?.lastModified()
                if (latest != null && latest >= Files.getLastModifiedTime(temp).toMillis()) {
                    Files.setLastModifiedTime(temp, FileTime.fromMillis(latest + 1))
                }
                Files.move(temp, target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
            previous.drop(LIMIT - 1).forEach { Files.delete(it.toPath()) }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) return
            entries().forEach { Files.delete(it.toPath()) }
        }
    }

    private fun entries(): List<File> {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid history directory")
        val files = directory.listFiles() ?: throw IOException("Cannot list listening history")
        return files.filter { entry.matches(it.name) && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }
    }

    private companion object {
        const val LIMIT = 12
        const val UUID_PATTERN = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"
        val attemptId = Regex(UUID_PATTERN)
        val entry = Regex("""$UUID_PATTERN(?:-(?:left|right)\.csv|\.pending)""")
        val lock = Any()
    }
}
