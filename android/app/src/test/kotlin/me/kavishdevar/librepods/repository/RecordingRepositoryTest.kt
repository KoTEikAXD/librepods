package me.kavishdevar.librepods.repository

import android.content.Context
import android.os.Environment
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class RecordingRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun historyKeepsSavedRecordingsAlongsideUnknownAndUnfinishedFiles() {
        val context = mock(Context::class.java)
        `when`(context.getExternalFilesDir(Environment.DIRECTORY_RECORDINGS)).thenReturn(folder.root)
        val repository = RecordingRepository(context)
        val saved = repository.createRecording()
        saved.file.writeBytes(byteArrayOf(1))
        folder.newFile("unrecognized.wav")
        folder.newFile("${saved.uuid}_2.wav.part")
        folder.newFolder("${saved.uuid}_3.wav")

        assertEquals(saved.file, repository.recordings().single().file)
    }
}
