# hfr-replay (working title)

A Minecraft 1.8.9 (Ornithe) mod that **records your game as data instead of video**, then
**renders it afterwards to a video at any frame rate** (600, 1000, 2000+ fps), made of real
game frames. You then feed that video to Interpolini for blending/color, with interpolation off.

> Name: **Aurender**. Status (2026-11-29): **We now build on luka's SubFrame (GPLv3) instead of starting from scratch.** Current plan: [docs/09-fork-plan.md](docs/09-fork-plan.md). Analysis: [docs/08-luka-subframe.md](docs/08-luka-subframe.md). Code: `mod/` (builds, unmodified so far).

## Why

Recording with OBS limits you to what OBS + the encoder can capture live, and anything
Interpolini has to *invent* between frames (fast flicks, the arm swing, hitbox lines) comes out
ghosty or noisy. If the game itself renders every frame afterwards, there is nothing to invent.

## What it should do (the wishlist)

- Always recording in the background, very cheaply.
- Press a clip key → save **the last ~20–30 seconds** (like the OBS replay buffer).
- The **same key press also tells OBS to save its replay buffer**, so you get desktop audio,
  Discord and mic for that clip.
- A simple in-game screen: **pick a clip → set fps/resolution/quality → drag start/end on a
  timeline (frame accurate) → Render.** Out comes a video with OBS's audio lined up.
- No free camera, no replay viewer. Only "select, trim, render".

## Read in this order

| File | What's in it |
|---|---|
| [docs/01-what-we-found.md](docs/01-what-we-found.md) | Everything we figured out tonight: duplicate frames, the 360 Hz limit, the OBS capture hook, Interpolini settings, the arm-swing and flick ghosting, framejob, luka. Also **every change made to your system and how to undo it.** |
| [docs/02-quick-test-obs-840fps.md](docs/02-quick-test-obs-840fps.md) | A no-code test to do first: can OBS record 840 fps directly now? |
| [docs/03-design.md](docs/03-design.md) | How the mod works, in detail: recording, clip saving, file format, sizes, rendering, OBS/audio, the render screen, risks. |
| [docs/04-roadmap.md](docs/04-roadmap.md) | Build order in small phases, each with a clear "done when". |
| [docs/05-linux-dev-setup.md](docs/05-linux-dev-setup.md) | **Beginner-friendly** guide to coding on Linux / Bazzite for this project. Start here before writing code. |
| [docs/06-glossary.md](docs/06-glossary.md) | Every jargon word used in these docs, explained. |
| [docs/07-open-questions.md](docs/07-open-questions.md) | Things we don't know yet and how to find out. |
| [docs/08-luka-subframe.md](docs/08-luka-subframe.md) | **luka's SubFrame replay system analysed: it already does this.** |
| [docs/09-fork-plan.md](docs/09-fork-plan.md) | **Current plan:** our own version of SubFrame. Build steps, license rules, work order. |

## Key facts about your setup (so nobody has to rediscover them)

- OS: **Bazzite 45 (KDE, Wayland, NVIDIA open driver)**, GPU **RTX 5070 Ti**.
- Main monitor **DP-5: 1920×1080 @ 359.93 Hz**; second monitor DP-4: 3440×1440 @ 144 Hz.
- Minecraft: **OneClient** (AppImage at `~/AppImages/oneclient.appimage`), instance
  **"1.8.9 Fabric" = Ornithe loader 0.20.1, Minecraft 1.8.9, Java 25 (Microsoft JDK 25.0.5.1)**.
  Instance folder: `~/.local/share/Polyfrost/OneClient/clusters/1.8.9 Fabric/`.
- OBS: **Flatpak** (`com.obsproject.Studio`), recording **420 fps, HEVC, NVENC, CQP 22**,
  now capturing via **obs-vkcapture "Game Capture"** (see docs/01).
- Interpolini 0.1.36 at `~/Apps/interpolini/`, your profile is **`blehhreal`**.
- Recordings land in `~/Videos/` as `Replay YYYY-MM-DD HH-MM-SS.mp4`.
