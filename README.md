# Doomscroll

**YouTube Shorts, Instagram Reels & TikTok, right inside Minecraft.** Watch, scroll, and like short-form videos in a clean HUD overlay without leaving the game.

## Features

- **YouTube Shorts, Instagram Reels & TikTok.** Switch platforms anytime inside the editor (`]`) or with a keybind.
- **Smooth scrolling.** Videos slide to the next one, drawn at your game's own frame rate.
- **Frameless HUD & Mini Mode.** Keep a full 9:16 video on screen or shrink it to a compact card with `[`.
- **Drag & resize anywhere.** Press `]` to move the player or pull any edge to resize it.
- **Controls in chat.** Open chat to scrub, change volume, toggle subtitles, like, or scroll through videos.
- **Autoscroll & keybinds.** Automatically moves to the next video, with hotkeys for everything.
- **Comments viewer.** Read comments and replies in a clean side panel with real emoji, avatars and sorting. Toggle it with the comments button or `,` and scroll with `Page Up` / `Page Down`. View only, no posting.
- **Sign in with your own browser window.** Connect an account from the editor for your own feed and likes. Sign in happens in a normal browser window, and Doomscroll keeps its own separate profile.
- **Hide from capture (Windows).** Optionally draw the HUD in a private overlay that screenshots, recordings and streams do not see. See the [limits](#hide-from-capture) below.
- **Light on FPS.** Videos decode in a separate process. With the Sleep setting on (the default) they pause while the HUD is hidden or the game is not focused.

![In-game HUD](https://cdn.modrinth.com/data/ILKmbOMr/images/aea3ecf19a1ff5601afa55a316081866edf35aa4.png)

Press `]` in game to open the editor, or `\` to show/hide the HUD.

## Requirements

- Minecraft 1.21, 1.21.1, 1.21.11, 26.1.x, 26.2.x, 26.3.x or 26.4.x, with the matching jar.
- Fabric Loader and [Fabric API](https://modrinth.com/mod/fabric-api). No other mods are needed.
- Windows. macOS and Linux are supported in code but untested.
- A Chromium based browser on your PC: Chrome, Edge, Brave, Vivaldi, Opera or Chromium. Doomscroll runs it in the background with its own profile and never touches your normal one.
- No such browser? Doomscroll offers a one-click download of Chrome for Testing. Nothing is downloaded until you ask for it. That copy is checked for updates every 14 days, because it has no updater of its own.

## Privacy

- The browser profile, with your sign-ins, stays on your PC in its own folder (`%LOCALAPPDATA%\Doomscroll` on Windows).
- Doomscroll controls the background browser through a DevTools port. It listens on this PC only, with a random port and address for every start, and it closes with the game. Like any program you run, other programs on your PC under your account could use it while the game is open.
- The sign-in window is a normal browser window without that port.

## Hide from capture

- Needs Windows 10 version 2004 or newer. It cannot be turned on elsewhere, but if a copied config already has it on, the HUD stays hidden there until you turn it off in the editor (`]`).
- Only the picture is hidden. **Audio is still captured**, so mute or use a separate audio track if that matters.
- Use windowed or borderless mode. In exclusive fullscreen the overlay may not be visible to you.
- The overlay shows only while Minecraft is the active window, and it goes away while an inventory or menu is open. The sound can keep playing meanwhile.
- If the private overlay cannot be used, the HUD stays hidden instead of showing up in your recording, and the sound can keep playing. The reason is only shown in the editor (`]`), as a short notice without any video details that recordings can see.
- The sign-in window is a normal window, so recordings can see it. The editor warns you before it opens.
- It cannot hide the HUD from a camera or from a capture card that records your monitor signal.
