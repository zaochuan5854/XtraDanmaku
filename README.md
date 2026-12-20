# XtraDanmaku

<img src="https://github.com/AndreyAsadchy/Xtra/blob/197ba90cac879abd2a5645393ce361847f12fa0b/app/src/main/ic_launcher-web.png" align="left" width="100"/>

XtraDanmaku is a fork of [Xtra](https://github.com/crackededed/Xtra), a Twitch player and browser for Android,
that adds niconico-style scrolling chat comments (danmaku) over the video.

</br>

## What this fork adds

- **Danmaku for live streams**: live chat messages scroll right to left over the player. Usernames are not shown.
- **Emotes**: Twitch, 7TV, BTTV and FFZ emotes are drawn inline.
- **Full-screen coverage**: in full screen, comments also flow over the black bars beside the video.
- **Readable at any size**: the text size is set for full screen and scales down with the video, so portrait mode fits about as many lines.
- **Toggle and settings**: a button in the player controls turns danmaku on or off (on by default). Settings → Danmaku sets duration, text size, display area, colors, opacity (default 70%) and power presets.
- **Low power**: comments are drawn with OpenGL ES 3 on a separate layer above the video, and drawing stops while no comments are on screen.

Danmaku works on live streams only (not VODs, clips or downloads) and needs chat to be enabled.
The renderer is ported from [twitch-comment-overlay](https://github.com/zaochuan5854/twitch-comment-overlay).
See [docs/DANMAKU.md](docs/DANMAKU.md) for the design.

## Download

Get the APK from the [latest release](https://github.com/zaochuan5854/XtraDanmaku/releases/tag/latest). Requires Android 11 or later.

The app uses the same package name and signing key as Xtra's GitHub releases, so it installs over Xtra and keeps your settings and login.
To go back, install the official [Xtra release](https://github.com/crackededed/Xtra/releases/tag/latest).

## License
XtraDanmaku, like Xtra, is licensed under the [GNU Affero General Public License v3.0](LICENSE).
