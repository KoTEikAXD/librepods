/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.bluetooth.aacp

/** Per AACP connection, under its publication lock. Never suppress the state update itself. */
internal class AcousticModeReports(private val now: () -> Long) {
    private var active: Any? = null
    private var baseline: Int? = null
    private var latest: Int? = null
    private var changed: Int? = null
    private var until = 0L
    private var learned: Pair<Int, Int>? = null

    fun begin(baseline: Int?): Any {
        this.baseline = baseline
        latest = baseline
        changed = null
        until = 0
        return Any().also { active = it }
    }

    fun finish(token: Any, roomVerified: Boolean? = null) {
        if (active !== token) return
        val original = baseline
        val temporary = changed
        if (roomVerified != null) {
            learned = if (roomVerified && original != null && temporary != null) original to temporary else null
        }
        active = null
        if (original != null && latest != original) until = now() + 2_000
    }

    fun reset() {
        active = null
        baseline = null
        changed = null
        latest = null
        until = 0
        learned = null
    }

    fun quiet(mode: Int, requested: Boolean): Boolean {
        if (requested) {
            baseline = null
            until = 0
            return false
        }
        if (active != null) {
            if (mode != baseline) {
                // Multiple distinct changes cannot establish a test preset.
                if (changed != null && changed != mode) baseline = null
                changed = mode
            }
            latest = mode
            return true
        }
        if (until == 0L || now() > until || mode == latest) return false
        until = 0
        return mode == baseline
    }

    // A quiet Island report alone is never permission to play a tone.
    fun matches(mode: Int): Boolean {
        val preset = learned ?: return false
        return active != null && baseline == preset.first && mode == preset.second && latest == mode
    }
}
