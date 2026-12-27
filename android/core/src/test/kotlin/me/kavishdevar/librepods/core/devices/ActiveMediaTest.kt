/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.core.devices

import android.media.AudioAttributes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveMediaTest {
    private data class Player(val usage: Int, val content: Int = AudioAttributes.CONTENT_TYPE_UNKNOWN,
        val onRoute: Boolean = true)

    private fun active(vararg players: Player) =
        hasActiveMedia(players.toList(), Player::usage, Player::content, Player::onRoute)

    private val podcast = Player(AudioAttributes.USAGE_MEDIA, AudioAttributes.CONTENT_TYPE_SPEECH)
    private val chime = Player(AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.CONTENT_TYPE_MUSIC, false)

    @Test fun anAlertCannotClaimStemsEvenWhenItsContentIsMusic() {
        assertFalse(active())
        assertFalse(active(chime.copy(onRoute = true)))
        assertFalse(active(Player(AudioAttributes.USAGE_NOTIFICATION_EVENT, AudioAttributes.CONTENT_TYPE_SPEECH)))
        assertFalse(active(Player(AudioAttributes.USAGE_ALARM, AudioAttributes.CONTENT_TYPE_MUSIC)))
        assertFalse(active(Player(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)))
        assertFalse(active(Player(AudioAttributes.USAGE_UNKNOWN)))
    }

    @Test fun mixedAlertsDoNotDisqualifyRealMediaOrEstablishItsRoute() {
        for (player in listOf(podcast, Player(AudioAttributes.USAGE_MEDIA), Player(AudioAttributes.USAGE_GAME),
            Player(AudioAttributes.USAGE_UNKNOWN, AudioAttributes.CONTENT_TYPE_MUSIC),
            Player(AudioAttributes.USAGE_UNKNOWN, AudioAttributes.CONTENT_TYPE_MOVIE),
            Player(AudioAttributes.USAGE_UNKNOWN, AudioAttributes.CONTENT_TYPE_SPEECH))) {
            assertTrue(active(player))
            assertTrue(active(player, chime))
            assertTrue(active(chime, player))
            assertFalse(active(chime.copy(onRoute = true), player.copy(onRoute = false)))
            assertFalse(active(player, player.copy(onRoute = false)))
        }
    }

    @Test fun ringingAndCallsBlockAClaimInEitherOrder() {
        for (usage in listOf(AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING, AudioAttributes.USAGE_NOTIFICATION_RINGTONE)) {
            val call = Player(usage, AudioAttributes.CONTENT_TYPE_SPEECH)
            assertFalse(active(call, podcast))
            assertFalse(active(podcast, call))
        }
    }
}
