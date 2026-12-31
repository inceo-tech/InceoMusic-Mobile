package io.github.grapedjuice.ytmrs.ui.np

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.player.Tempo
import io.github.grapedjuice.ytmrs.player.YtmServices
import io.github.grapedjuice.ytmrs.player.episode
import io.github.grapedjuice.ytmrs.ui.ComputerSpeedSheet
import io.github.grapedjuice.ytmrs.ui.Icons
import io.github.grapedjuice.ytmrs.ui.SpeedSheet
import io.github.grapedjuice.ytmrs.ui.computerSpeed

/**
 * The song's sound: opens the speed sheet. There while "Speed and effects" is on, or the song that
 * plays is remembered with a sound of its own, or is an episode. While a computer's player is shown,
 * it opens that one's.
 */
internal val soundAction = NpAction { scene ->
    val ui = scene.ui
    val there = computerSpeed(ui)
    if (there != null && scene.away && !scene.empty) {
        val words = there.takeIf { it != 1f }?.let(Tempo::times)
        return@NpAction NpButton(Icons.Gauge, stringResource(R.string.set_sound), words = words) { ui.openSheet { ComputerSpeedSheet(ui) } }
    }
    val services = YtmServices.get(LocalContext.current)
    val inUse by services.playbackPrefs.tempoOn.collectAsState()
    val own by services.soundMemory.own.collectAsState()
    val speed by services.playbackPrefs.speed.collectAsState()
    val jam by ui.player.jam.state.collectAsState()
    val episode = scene.queue.current?.item?.episode == true
    if (scene.empty || scene.away || !(inUse || own || episode)) return@NpAction null
    val words = when {
        own -> stringResource(R.string.own_sound)
        inUse && !jam.active && speed != 1f -> Tempo.times(speed)
        else -> null
    }
    NpButton(Icons.Gauge, stringResource(R.string.set_sound), words = words) { ui.openSheet { SpeedSheet(ui) } }
}
