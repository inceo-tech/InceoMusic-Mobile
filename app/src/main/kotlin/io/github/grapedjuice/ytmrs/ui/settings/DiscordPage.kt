package io.github.grapedjuice.ytmrs.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.discord.DiscordBadge
import io.github.grapedjuice.ytmrs.discord.DiscordButton
import io.github.grapedjuice.ytmrs.discord.DiscordLineField
import io.github.grapedjuice.ytmrs.discord.DiscordStatusText
import io.github.grapedjuice.ytmrs.ui.AccountState
import io.github.grapedjuice.ytmrs.ui.AppModel
import io.github.grapedjuice.ytmrs.ui.Choice
import io.github.grapedjuice.ytmrs.ui.ChoiceMenu
import io.github.grapedjuice.ytmrs.ui.ConfirmAsk
import io.github.grapedjuice.ytmrs.ui.Icons
import io.github.grapedjuice.ytmrs.ui.LocalUi
import io.github.grapedjuice.ytmrs.ui.SettingsPage
import io.github.grapedjuice.ytmrs.ui.SheetButton
import io.github.grapedjuice.ytmrs.ui.Ytm

/** Settings > Connect > Discord. */
internal val discordSection = SettingsSection(
    page = SettingsPage.Discord,
    group = R.string.grp_connect,
    icon = Icons.Discord,
    title = R.string.discord,
    detail = { stringResource(R.string.discord_detail) },
    words = "discord rich presence rpc status card buttons artwork time",
    shown = ::hasDiscord,
) { DiscordPage(it) }

@Composable
internal fun DiscordPage(model: AppModel) {
    val c = model.connections
    val ui = LocalUi.current
    val discordState by c.discordState.collectAsState()
    val accountState by model.account.state.collectAsState()
    val youtube = (accountState as? AccountState.SignedIn)?.info
    // One thing at a time: nothing is started while a sign-in or the download is under way.
    val waiting = discordState.signingIn || discordState.busy
    val askDownload = {
        ui.ask(
            ConfirmAsk(ui.string(R.string.discord_download_title), ui.string(R.string.discord_download_body), ui.string(R.string.discord_download_action)) {
                if (c.discordState.value.authenticated) {
                    c.setDiscordEnabled(true)
                } else {
                    c.discord.downloadComponent { c.discord.startOAuth() }
                }
            },
        )
    }
    Column {
        Group(stringResource(R.string.discord)) {
            val account = when {
                discordState.authenticated -> discordState.accountName?.let { stringResource(R.string.discord_connected_as, it) }
                    ?: stringResource(R.string.discord_connected)
                discordState.signingIn -> stringResource(R.string.discord_signing_in)
                else -> stringResource(R.string.discord_sign_in_detail)
            }
            Service(stringResource(R.string.discord), account) {
                if (discordState.authenticated) {
                    SheetButton(stringResource(R.string.discord_disconnect), filled = false, enabled = true) { c.discord.disconnect() }
                } else {
                    SheetButton(stringResource(R.string.discord_connect), filled = true, enabled = !waiting) {
                        if (!discordState.runtimeInstalled) askDownload() else c.discord.startOAuth()
                    }
                }
            }
            discordState.error?.let { Trouble(it) }
            Divider()
            val detail = when {
                discordState.busy -> stringResource(R.string.discord_downloading)
                !discordState.authenticated && !discordState.signingIn -> stringResource(R.string.discord_sign_in_detail)
                else -> stringResource(R.string.discord_detail)
            }
            Toggle(stringResource(R.string.discord_rich_presence), detail, discordState.enabled) { on ->
                if (on && waiting) return@Toggle
                if (on && !discordState.runtimeInstalled) {
                    askDownload()
                } else if (on && !discordState.authenticated) {
                    c.discord.startOAuth()
                } else {
                    c.setDiscordEnabled(on)
                }
            }
            if (discordState.busy) {
                val p = discordState.downloadProgress
                if (p != null) {
                    LinearProgressIndicator(
                        progress = { p },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        color = Ytm.accent,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        color = Ytm.accent,
                    )
                }
            }
            Divider()
            Toggle(stringResource(R.string.discord_show_when_paused), null, discordState.showWhenPaused) { c.discord.setShowWhenPaused(it) }
            Divider()
            Toggle(stringResource(R.string.discord_hide_details), null, discordState.hideDetails) { c.discord.setHideDetails(it) }
            Divider()
            NavRow(Icons.Refresh, stringResource(R.string.discord_reset), stringResource(R.string.discord_reset_detail)) { c.discord.resetPreferences() }
        }
        Group(stringResource(R.string.discord_preview)) {
            DiscordPreview(discordState, youtube?.name, youtube?.photo)
        }
        Group(stringResource(R.string.discord_status_group)) {
            NavRow(Icons.Link, stringResource(R.string.discord_status_text), stringResource(discordState.statusText.labelRes)) {
                val items = DiscordStatusText.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_status_text), items.map { Choice(ui.string(it.labelRes), null, it == discordState.statusText) }) { c.discord.setStatusText(items[it]) })
            }
            Divider()
            Column(Modifier.found(stringResource(R.string.discord_app_name)).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                val label = stringResource(R.string.discord_app_name)
                Text(label, color = Ytm.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    stringResource(R.string.discord_app_name_hint),
                    color = Ytm.dim,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
                Box(Modifier.fillMaxWidth().fieldBox(high = 44.dp, side = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (discordState.appName.isEmpty()) {
                        Text(stringResource(R.string.app_name), color = Ytm.faint, fontSize = 14.sp)
                    }
                    val appNameState = rememberTextFieldState(discordState.appName)
                    LaunchedEffect(discordState.appName) {
                        if (appNameState.text.toString() != discordState.appName) {
                            appNameState.edit { replace(0, length, discordState.appName) }
                        }
                    }
                    LaunchedEffect(appNameState.text) {
                        val t = appNameState.text.toString()
                        if (t != discordState.appName) c.discord.setAppName(t)
                    }
                    BasicTextField(
                        state = appNameState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = TextStyle(color = Ytm.text, fontSize = 14.sp),
                        cursorBrush = SolidColor(Ytm.accent),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                    )
                }
            }
        }
        Group(stringResource(R.string.discord_card_group)) {
            NavRow(Icons.Link, stringResource(R.string.discord_line_1), stringResource(discordState.line1.labelRes)) {
                val items = DiscordLineField.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_line_1), items.map { Choice(ui.string(it.labelRes), null, it == discordState.line1) }) { c.discord.setLine1(items[it]) })
            }
            Divider()
            NavRow(Icons.Link, stringResource(R.string.discord_line_2), stringResource(discordState.line2.labelRes)) {
                val items = DiscordLineField.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_line_2), items.map { Choice(ui.string(it.labelRes), null, it == discordState.line2) }) { c.discord.setLine2(items[it]) })
            }
            Divider()
            Toggle(stringResource(R.string.discord_show_artwork), null, discordState.showArtwork) { c.discord.setShowArtwork(it) }
            Divider()
            NavRow(Icons.Link, stringResource(R.string.discord_badge), stringResource(discordState.badge.labelRes)) {
                val items = DiscordBadge.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_badge), items.map { Choice(ui.string(it.labelRes), null, it == discordState.badge) }) { c.discord.setBadge(items[it]) })
            }
            Divider()
            NavRow(Icons.Link, stringResource(R.string.discord_line_3), stringResource(discordState.line3.labelRes)) {
                val items = DiscordLineField.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_line_3), items.map { Choice(ui.string(it.labelRes), null, it == discordState.line3) }) { c.discord.setLine3(items[it]) })
            }
            Divider()
            Toggle(stringResource(R.string.discord_show_timestamps), null, discordState.showTimestamps) { c.discord.setShowTimestamps(it) }
            Divider()
            Toggle(stringResource(R.string.discord_link_line_1), stringResource(R.string.discord_link_line_1_detail), discordState.linkLine1) { c.discord.setLinkLine1(it) }
            Divider()
            Toggle(stringResource(R.string.discord_link_line_2), stringResource(R.string.discord_link_line_2_detail), discordState.linkLine2) { c.discord.setLinkLine2(it) }
            Divider()
            Toggle(stringResource(R.string.discord_link_artwork), stringResource(R.string.discord_link_artwork_detail), discordState.linkArtwork) { c.discord.setLinkArtwork(it) }
        }
        Group(stringResource(R.string.discord_buttons_group)) {
            Toggle(stringResource(R.string.discord_show_buttons), null, discordState.showButtons) { c.discord.setShowButtons(it) }
            Divider()
            NavRow(Icons.Link, stringResource(R.string.discord_first_button), stringResource(discordState.firstButton.labelRes)) {
                val items = DiscordButton.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_first_button), items.map { Choice(ui.string(it.labelRes), if (it == DiscordButton.LISTEN_TOGETHER) ui.string(R.string.discord_listen_together_note) else null, it == discordState.firstButton) }) { c.discord.setFirstButton(items[it]) })
            }
            Divider()
            NavRow(Icons.Link, stringResource(R.string.discord_second_button), stringResource(discordState.secondButton.labelRes)) {
                val items = DiscordButton.entries
                ui.openChoice(ChoiceMenu(ui.string(R.string.discord_second_button), items.map { Choice(ui.string(it.labelRes), if (it == DiscordButton.LISTEN_TOGETHER) ui.string(R.string.discord_listen_together_note) else null, it == discordState.secondButton) }) { c.discord.setSecondButton(items[it]) })
            }
        }
    }
}
