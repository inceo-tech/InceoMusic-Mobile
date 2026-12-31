package io.github.grapedjuice.ytmrs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.link.LinkCmd
import io.github.grapedjuice.ytmrs.link.LinkEffects
import io.github.grapedjuice.ytmrs.player.RoomSize
import io.github.grapedjuice.ytmrs.player.Tempo
import kotlin.math.roundToInt

/**
 * The speed the picked computer plays at: 1 in a jam, whatever is set there. Null when the phone plays,
 * or the computer has no speed and effects to set (an older one, or it has them off).
 */
@Composable
internal fun computerSpeed(ui: Ui): Float? {
    val link by ui.player.link.now.collectAsState()
    val state = link.chosen?.remote?.playing?.state
    return state?.effects?.let { if (state.jam) 1f else it.speed }
}

/** "Speed and effects" in Now Playing's menu while a computer plays. */
@Composable
internal fun ComputerSpeedMenuItem(ui: Ui) {
    val speed = computerSpeed(ui) ?: return
    MenuItem(
        Icons.Gauge, stringResource(R.string.speed_and_effects),
        trailing = { Text(Tempo.times(speed), color = Ytm.dim, style = tight(14.sp, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum")) },
    ) {
        ui.closeAll()
        ui.openSheet { ComputerSpeedSheet(ui) }
    }
}

/** The computer's speed and effects, set there. It closes when there is no such computer any more. */
@Composable
internal fun ComputerSpeedSheet(ui: Ui) {
    val link by ui.player.link.now.collectAsState()
    val computer = link.chosen
    val state = computer?.remote?.playing?.state
    val effects = state?.effects
    LaunchedEffect(effects == null) { if (effects == null) ui.closeSheet() }
    if (effects == null) return
    ComputerSpeed(computer.computer.name, effects, on = computer.on, jam = state.jam, put = ui.player.link::effects)
}

/** [on]: the computer is connected, and hears what is set ([put]). */
@Composable
internal fun ComputerSpeed(name: String, effects: LinkEffects, on: Boolean, jam: Boolean, put: (LinkCmd.Effects) -> Unit) {
    val enabled = on && !jam
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = sheetBottom())) {
        SheetTitle(stringResource(R.string.speed_and_effects))
        Text(
            stringResource(if (jam) R.string.computer_effects_jam else R.string.computer_effects_detail, name),
            color = Ytm.dim, fontSize = 13.5.sp, lineHeight = 1.35.em, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
        )
        Column(Modifier.padding(horizontal = 6.dp)) {
            SpeedLines(
                effects.speed, effects.keepPitch, effects.transpose, enabled, Ytm.menu,
                setSpeed = { put(LinkCmd.Effects(speed = it)) }, setTranspose = { put(LinkCmd.Effects(transpose = it)) },
            )
            Spacer(Modifier.height(6.dp))
            Column(Modifier.padding(horizontal = 14.dp)) {
                Stepped(
                    effects.bass.toFloat(), 0f, 100f, 5f, 0f, enabled, stringResource(R.string.eq_bass_boost),
                    if (effects.bass == 0) stringResource(R.string.off) else stringResource(R.string.percent, effects.bass),
                    stringResource(R.string.less_bass), stringResource(R.string.more_bass), Ytm.menu,
                ) { put(LinkCmd.Effects(bass = it.roundToInt())) }
            }
            Spacer(Modifier.height(6.dp))
            ReverbLines(
                effects.reverb, RoomSize.fromKey(effects.room), enabled, Ytm.menu,
                setReverb = { put(LinkCmd.Effects(reverb = it)) }, setRoom = { put(LinkCmd.Effects(room = it.key)) },
            )
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp), horizontalArrangement = Arrangement.End) {
            val changed = Tempo.changed(effects.speed, effects.transpose) || effects.bass > 0 || effects.reverb > 0
            SheetButton(stringResource(R.string.back_to_normal), filled = false, enabled = enabled && changed) { put(LinkCmd.Effects.NORMAL) }
        }
    }
}
