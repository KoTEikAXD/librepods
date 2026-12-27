/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import android.media.AudioAttributes
import android.media.AudioPlaybackConfiguration

/** Callers supply active players. Only media players need to match the selected route. */
fun hasActiveMedia(active: List<AudioPlaybackConfiguration>,
    onRoute: (AudioPlaybackConfiguration) -> Boolean = { true }): Boolean =
    hasActiveMedia(active, { it.audioAttributes.usage }, { it.audioAttributes.contentType }, onRoute)

internal inline fun <T> hasActiveMedia(active: List<T>, usage: (T) -> Int, contentType: (T) -> Int,
    onRoute: (T) -> Boolean): Boolean {
    var found = false
    for (player in active) {
        // A notification can contain music. Only fall back to content for unspecified usage.
        val media = when (usage(player)) {
            AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME -> true
            AudioAttributes.USAGE_UNKNOWN -> when (contentType(player)) {
                AudioAttributes.CONTENT_TYPE_MUSIC, AudioAttributes.CONTENT_TYPE_MOVIE,
                AudioAttributes.CONTENT_TYPE_SPEECH -> true
                else -> false
            }
            AudioAttributes.USAGE_VOICE_COMMUNICATION, AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
            AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> return false
            else -> false
        }
        if (media) {
            if (!onRoute(player)) return false
            found = true
        }
    }
    return found
}
