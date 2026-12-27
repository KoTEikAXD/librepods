/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.presentation.screens.apple

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.core.bluetooth.att.types.parseHearingAidSettingsResponse
import me.kavishdevar.librepods.core.devices.HearingBackup
import me.kavishdevar.librepods.core.devices.HearingReading
import me.kavishdevar.librepods.core.devices.HearingRestoreResult
import me.kavishdevar.librepods.core.devices.applyAudiogram
import me.kavishdevar.librepods.core.devices.readHearingBackup
import me.kavishdevar.librepods.presentation.viewmodel.AppleViewModel
import me.kavishdevar.librepods.utils.HearingBackupStore

/** Retain the exact connection and reading that were reviewed, never a saved-instance copy. */
internal class AudiogramReviewResult(
    val message: Int,
    val confirmation: AudiogramConfirmation? = null,
)

internal class AudiogramConfirmation(
    val leftChanges: Int,
    val rightChanges: Int,
    val replacesSnapshot: Boolean,
    val apply: suspend () -> Int,
)

internal class AudiogramApply(
    private val viewModel: AppleViewModel,
    private val pair: String,
    private val session: Long,
) {
    private val device = viewModel.hearingBackupDevice
    private val store = HearingBackupStore(device.context)

    suspend fun review(draft: AudiogramDraft, baseline: ByteArray): AudiogramReviewResult {
        if (!viewModel.hearingEditorsIdle()) return AudiogramReviewResult(R.string.audiogram_idle)
        return withContext(Dispatchers.IO) {
            val reading = checkedOperation { device.readHearingBackup(session, pair) }
                ?: return@withContext AudiogramReviewResult(R.string.audiogram_idle)
            checkedOperation { prepare(draft, baseline, reading) }
                ?: AudiogramReviewResult(R.string.audiogram_backup_failed)
        }
    }

    private fun prepare(draft: AudiogramDraft, baseline: ByteArray, reading: HearingReading): AudiogramReviewResult {
        val live = reading.profile
        val fitted = parseHearingAidSettingsResponse(baseline)
        if (fitted == null || !live.matchesFitting(baseline)) return AudiogramReviewResult(R.string.audiogram_changed)
        val left = draft.left.thresholds(fitted.leftEQ)
        val right = draft.right.thresholds(fitted.rightEQ)
        val leftCount = draft.left.differences(fitted.leftEQ)
        val rightCount = draft.right.differences(fitted.rightEQ)
        val same = leftCount + rightCount == 0
        if (!same && live.withAudiogram(left, right) == null) return AudiogramReviewResult(R.string.audiogram_unsupported)
        val previous = store.load(pair, beforeImport = true)
        val replace = previous != null && !previous.contentEquals(live.encode())
        // A comparison or a cancelled review must never discard the last rollback point.
        if (!replace) backup(live, previous) else checkNotNull(HearingBackup.decode(pair, previous))
        if (same) return AudiogramReviewResult(
            if (replace) R.string.audiogram_already_matches else R.string.audiogram_matches_saved
        )
        return AudiogramReviewResult(if (replace) R.string.audiogram_replace else R.string.audiogram_saved,
            AudiogramConfirmation(leftCount, rightCount, replace) { commit(reading, previous, left, right) })
    }

    private fun backup(profile: HearingBackup, previous: ByteArray?): HearingBackup {
        store.saveBeforeImport(pair, profile.encode(), previous)
        val bytes = checkNotNull(store.load(pair, beforeImport = true))
        check(bytes.contentEquals(profile.encode()))
        return checkNotNull(HearingBackup.decode(pair, bytes))
    }

    private suspend fun commit(
        reading: HearingReading, previous: ByteArray?, left: FloatArray, right: FloatArray,
    ): Int {
        if (!viewModel.hearingEditorsIdle()) return R.string.audiogram_idle
        return withContext(Dispatchers.IO) {
            val profile = reading.profile
            if (!profile.stillMatches(device.state.value)) return@withContext R.string.audiogram_changed
            checkedOperation {
                var backupFailed = false
                val result = device.applyAudiogram(reading, left, right) {
                    checkedOperation { backup(profile, previous ?: profile.encode()) }
                        .also { backupFailed = it == null }
                }
                when (result) {
                    HearingRestoreResult.RESTORED -> R.string.audiogram_applied
                    HearingRestoreResult.RECHECK -> if (backupFailed) R.string.audiogram_backup_failed else R.string.audiogram_recheck
                    HearingRestoreResult.PARTIAL -> R.string.audiogram_partial
                }
            } ?: R.string.audiogram_partial
        }
    }

    // Transport and file exceptions may contain a private path or a device identifier.
    // Return a phase-specific failure to the UI without logging either.
    private inline fun <T> checkedOperation(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (expectedFailure: java.io.IOException) {
        null
    } catch (expectedFailure: IllegalStateException) {
        null
    } catch (expectedFailure: IllegalArgumentException) {
        null
    } catch (expectedFailure: SecurityException) {
        null
    }
}
