package io.github.grapedjuice.ytmrs.ui.settings

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.discord.APP_ICON_URL
import io.github.grapedjuice.ytmrs.discord.DiscordBadge
import io.github.grapedjuice.ytmrs.discord.DiscordButton
import io.github.grapedjuice.ytmrs.discord.DiscordCard
import io.github.grapedjuice.ytmrs.discord.DiscordCardTexts
import io.github.grapedjuice.ytmrs.discord.DiscordPlayback
import io.github.grapedjuice.ytmrs.discord.DiscordRpcState
import io.github.grapedjuice.ytmrs.discord.discordCard
import io.github.grapedjuice.ytmrs.ui.Icons
import io.github.grapedjuice.ytmrs.ui.Ytm
import kotlinx.coroutines.delay

// The card is dark under every theme of the app, so its colors are its own.
private val CardBack = Color(0xFF1E1F22)
private val CardText = Color(0xFFDBDEE1)
private val CardDim = Color(0xFFB5BAC1)
private val CardButton = Color(0xFF35373C)
private val CardRing = Color(0xFF111214)
private val Online = Color(0xFF23A55A)

private const val SAMPLE_ID = "sample"

/** When the card is worked out for: the clock's time, and the phone's time since it started. */
private class PreviewTime(val wall: Long, val elapsed: Long)

private fun previewTime() = PreviewTime(System.currentTimeMillis(), SystemClock.elapsedRealtime())

/**
 * What others see on Discord under [state]: the profile card and the member list row. Without a
 * Discord account the row has [youtubeName] and [youtubePhoto].
 */
@Composable
internal fun DiscordPreview(state: DiscordRpcState, youtubeName: String?, youtubePhoto: String?) {
    var time by remember(state.playback) { mutableStateOf(previewTime()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.playback, lifecycle) {
        if (state.playback?.isPlaying != true) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                time = previewTime()
                delay(1000L)
            }
        }
    }
    // Before anything has played, a made-up song shows what the settings do.
    val playback = state.playback ?: DiscordPlayback(
        title = stringResource(R.string.discord_field_song_title),
        artist = stringResource(R.string.discord_field_artist),
        album = stringResource(R.string.discord_field_album),
        artworkUrl = null,
        mediaId = SAMPLE_ID,
        positionMs = 79_000L,
        durationMs = 210_000L,
        isPlaying = true,
        moving = true,
        speed = 1f,
        // The same moment the card is worked out for, so it stands at 1:19.
        atElapsedMs = time.elapsed,
        artistId = SAMPLE_ID,
        albumId = SAMPLE_ID,
    )
    val labels = DiscordButton.entries.associateWith { if (it == DiscordButton.NONE) "" else stringResource(it.previewLabelRes) }
    val texts = DiscordCardTexts(stringResource(R.string.discord_paused)) { labels.getValue(it) }
    val card = discordCard(playback, state, state.jamLink, state.artistPicUrl, texts, time.wall, time.elapsed)

    val onDiscord = state.authenticated || state.accountName != null
    val photoUrl = if (onDiscord) state.accountAvatar else youtubePhoto
    // Keyed, so one account's photo is never left beside the other's name.
    val photo = key(photoUrl) { rememberSmallCover(photoUrl) }
    val userName = (if (onDiscord) state.accountName else youtubeName?.takeIf { it.isNotBlank() })
        ?: stringResource(R.string.app_name)

    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(stringResource(R.string.discord_profile_card))
        if (card != null) {
            ProfileCard(card, state.hideDetails, state.badge == DiscordBadge.APP_ICON, time.wall)
        } else if (!playback.isPlaying) {
            Text(stringResource(R.string.discord_preview_none), color = Ytm.dim, fontSize = 13.sp)
        }
        Label(stringResource(R.string.discord_member_list))
        MemberRow(userName, photo, card)
        Text(stringResource(R.string.discord_buttons_note), color = Ytm.dim, fontSize = 12.sp)
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Ytm.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

/** The card on a profile. With details [hidden], Discord shows its header alone. */
@Composable
private fun ProfileCard(card: DiscordCard, hidden: Boolean, appBadge: Boolean, now: Long) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBack).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.discord_listening_to, card.name),
                color = CardDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text("•••", color = CardDim, fontSize = 12.sp)
        }
        if (!hidden) CardBody(card, appBadge, now)
    }
}

/** The cover, the lines and the buttons. */
@Composable
private fun CardBody(card: DiscordCard, appBadge: Boolean, now: Long) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(64.dp)) {
            LargeImage(card.largeImageUrl)
            Badge(card, appBadge, Modifier.align(Alignment.BottomEnd))
        }
        Spacer(Modifier.width(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            card.line1?.takeIf { it.isNotEmpty() }?.let { CardLine(it, CardText, 14.sp, FontWeight.Bold) }
            card.line2?.takeIf { it.isNotEmpty() }?.let { CardLine(it, CardDim, 13.sp) }
            card.line3?.takeIf { it.isNotEmpty() }?.let { CardLine(it, CardDim, 12.sp) }
            card.startMs?.let { start ->
                // Paused, the start is far off in the future: that is 0:00.
                val length = card.endMs?.let { (it - start).coerceAtLeast(0L) } ?: Long.MAX_VALUE
                val seconds = (now - start).coerceIn(0L, length) / 1000L
                CardLine("♫ ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", Online, 12.sp, FontWeight.SemiBold)
            }
        }
    }
    card.buttons.forEach { button ->
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(CardButton).padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(button.label, color = CardText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun CardLine(text: String, color: Color, size: TextUnit, weight: FontWeight? = null) {
    Text(text, color = color, fontSize = size, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The cover; the app's icon when the card has none, as Discord shows it. */
@Composable
private fun LargeImage(url: String?) {
    val art = rememberSmallCover(url)
    val appIcon = rememberSmallCover(APP_ICON_URL)
    if (art != null) {
        Picture(art, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)))
    } else if (appIcon != null) {
        Picture(appIcon, Modifier.size(64.dp).clip(CircleShape))
    } else {
        Letter("A", 64.dp, 22.sp, Ytm.accent.copy(alpha = 0.25f))
    }
}

/** The small image on the cover's corner, when the card has one. */
@Composable
private fun Badge(card: DiscordCard, appBadge: Boolean, modifier: Modifier) {
    val url = card.smallImageUrl ?: return
    val image = key(url) { rememberSmallCover(url) }
    // Without the picture there is still the pause mark or the app's letter.
    if (image == null && card.isPlaying && !appBadge) return
    Box(modifier.size(22.dp).clip(CircleShape).background(CardRing).padding(2.dp), contentAlignment = Alignment.Center) {
        if (image != null) {
            Picture(image, Modifier.size(18.dp).clip(CircleShape))
        } else if (!card.isPlaying) {
            Icon(Icons.Pause, contentDescription = null, tint = CardText, modifier = Modifier.size(12.dp))
        } else {
            Letter("A", 18.dp, 10.sp, Ytm.accent)
        }
    }
}

@Composable
private fun Picture(image: ImageBitmap, modifier: Modifier) {
    Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}

/** A letter in a circle, where there is no picture. */
@Composable
private fun Letter(letter: String, size: Dp, fontSize: TextUnit, back: Color) {
    Box(Modifier.size(size).clip(CircleShape).background(back), contentAlignment = Alignment.Center) {
        Text(letter, color = Color.White, fontSize = fontSize, fontWeight = FontWeight.Bold)
    }
}

/** The row in a server's member list: who, and what they listen to. */
@Composable
private fun MemberRow(userName: String, photo: ImageBitmap?, card: DiscordCard?) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardBack).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp)) {
            if (photo != null) {
                Picture(photo, Modifier.size(34.dp).clip(CircleShape))
            } else {
                Letter(userName.firstOrNull()?.uppercase() ?: "A", 34.dp, 14.sp, Ytm.accent.copy(alpha = 0.35f))
            }
            Box(Modifier.align(Alignment.BottomEnd).size(10.dp).clip(CircleShape).background(Online))
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(userName, color = CardText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (card != null) {
                val heard = card.memberText
                CardLine(if (heard == card.name) heard else "♫ $heard", CardDim, 12.sp)
            }
        }
    }
}
