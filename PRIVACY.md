# Privacy

Aeri for Android has no accounts of its own, no ads, no analytics and no crash reporting. It only talks to the services below, and each of them sees your IP address.

## What it connects to

- **YouTube Music, YouTube and Google:** browsing, search, playback and sign-in. Signed in, your likes, playlists and history change in your account. Songs you pick to upload go to that account with their file name, and so does a picture you pick as a playlist's cover, without its name or where it was taken.
- **Lyrics:** the details of the song playing, and of songs you download (title, artist, album, length and YouTube ID) go to `lyrics.aerimusic.app`, a cache I run in front of Better Lyrics, with the app's version and processor type. Unison and LRCLib get song details too, and NetEase if you turn it on.
- **Translation and romanization:** Unison or Google Translate gets the lyric lines. Translation is off until you turn it on; romanization is on by default.
- **GitHub:** app updates, once a day unless you turn it off, and headphone EQ curves when you pick one.

Only when you use the feature:

- **SponsorBlock:** the start of a hash of the video's ID, so it doesn't learn which video is playing.
- **Recognize a song:** Shazam gets a fingerprint of what the microphone hears, never the recording. Nothing else uses the microphone.
- **Last.fm and ListenBrainz:** what you play.
- **Discord:** if you sign in with Discord, Aeri reads your Discord display name and profile picture (to show in Settings and the preview), stores your OAuth tokens encrypted on your phone (never backed up), and revokes/deletes them when you disconnect. Discord gets what you're playing (title, artist, album, cover link, playback time, and your Jam room link if you enable the **Listen together** button, depending on your settings) to show on your profile. Turning it on downloads the Discord Social SDK component from my server at `files.aerimusic.app`.
- **Listen together:** my server at `jam.aerimusic.app` gets the room code, the queue, the place in the song and your name, which is your YouTube account name unless you type another. Others in the room see it. No audio goes through it.
- **Audio sources you add:** the title and artist of your songs, at the address you gave.
- **Animated covers:** off until you turn them on. While Now Playing is open, Apple Music gets the title, artist and album of the song playing, and the clip is downloaded from Apple.
- **Links and playlist import:** Spotify, Apple, Shazam or TikTok, to read the link.
- **Signing in to Spotify:** you sign in on Spotify's own page. The app keeps only Spotify's sign-in cookie, encrypted on your phone. It goes to Spotify alone, is only used to read your name, playlists and Liked Songs for an import, and is never put in a backup. **Sign out of Spotify** on the import page removes it.

My two servers run on Cloudflare, which may log requests. For Listen together, that can include your name.

## On your local network

- **Speakers and TVs** get the song you send them, with its title, artist and cover.
- **Aeri Link:** a computer you pair with gets what's playing, the queue, equalizer settings and hidden songs, and your playback and list settings, your audio sources and the plays of your listening history only if you share them, each with that computer alone. The connection is encrypted.

## On your phone

- Sign-ins are encrypted. History, settings and downloads stay in the app and are left out of Android's cloud backup.
- Backups you make are unencrypted files. Sign-ins are left out unless you include them; if you do, anyone with the file can use your accounts.
- Songs saved as files, if you turn that on, go in the folder you choose. Any app allowed to read that folder can read them.
- Uninstalling the app removes everything except backup files and songs you saved as files.

Questions or problems: [open an issue](https://github.com/grapedjuice/aeri-mobile/issues).
