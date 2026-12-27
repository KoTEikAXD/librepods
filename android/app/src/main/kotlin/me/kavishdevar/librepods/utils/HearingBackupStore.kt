/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import android.content.Context
import me.kavishdevar.librepods.core.devices.HearingBackup
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/** A plain binary record plus a four-byte corruption check. Only the main app writes it. */
internal class HearingBackupStore(private val directory: File) {
    constructor(context: Context) : this(context.noBackupFilesDir)

    fun load(pair: String, beforeImport: Boolean = false): ByteArray? = synchronized(lock) {
        val target = fileFor(pair, beforeImport)
        val input = try {
            Files.newInputStream(target.toPath())
        } catch (_: NoSuchFileException) {
            return@synchronized null
        }
        DataInputStream(input).use {
            val size = target.length() - Int.SIZE_BYTES
            require(size in 1..4096L)
            val payload = ByteArray(size.toInt()).also(it::readFully)
            check(it.readInt() == checksum(payload) && it.read() == -1)
            payload
        }
    }

    fun saveNew(pair: String, payload: ByteArray) = synchronized(lock) {
        write(pair, verifiedSnapshot(pair, payload), beforeImport = false)
    }

    /** Keep the immutable original and a separate snapshot taken just before the latest import. */
    fun saveBeforeImport(pair: String, payload: ByteArray, expectedPrevious: ByteArray? = null) = synchronized(lock) {
        val snapshot = verifiedSnapshot(pair, payload)
        val original = load(pair)
        val previous = load(pair, beforeImport = true)
        // A review can create an empty slot. Only the exact snapshot reviewed may be replaced.
        check(previous.contentEquals(expectedPrevious))
        // A surviving undo snapshot means this isn't a first import. Preserve it if the original was lost.
        check(previous == null || original != null)
        if (original != null) checkNotNull(HearingBackup.decode(pair, original))
        if (previous != null) checkNotNull(HearingBackup.decode(pair, previous))
        if (original == null) write(pair, snapshot, beforeImport = false)
        if (!snapshot.contentEquals(previous)) write(pair, snapshot, beforeImport = true)
    }

    private fun verifiedSnapshot(pair: String, payload: ByteArray): ByteArray =
        requireNotNull(HearingBackup.decode(pair, payload)).encode()

    private fun write(pair: String, payload: ByteArray, beforeImport: Boolean) {
        val target = fileFor(pair, beforeImport)
        if (!beforeImport) check(!target.exists())
        val temp = File.createTempFile("hearing-", ".pending", directory)
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(payload)
                DataOutputStream(stream).writeInt(checksum(payload))
                stream.fd.sync()
            }
            if (beforeImport) {
                Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } else {
                Files.move(temp.toPath(), target.toPath())
            }
            check(payload.contentEquals(load(pair, beforeImport)))
        } finally {
            Files.deleteIfExists(temp.toPath())
        }
    }

    private fun fileFor(pair: String, beforeImport: Boolean): File {
        require(pair.matches(Regex("[0-9a-f]{64}")))
        val slot = if (beforeImport) "before-import" else "original"
        return File(directory, "hearing-$slot-$pair.bin")
    }

    private fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt()

    private companion object {
        val lock = Any()
    }
}
