# Free My TV Fizzfork

A personal fork of [Free My TV](https://github.com/simbasjungles/free-my-tv), the Android TV / Google TV home screen. This fork turns the home screen into a glassy, iPhone-like look ("Russian" UI on the TV in the screenshots) and integrates the Lampa app.

![Twitch focused: its own wallpaper and purple clock](screenshots/home.jpg)

## What's different in this fork

- **Glass clock look** (default without a TMDB key): a large frosted glass slab over an emerald aurora, a giant gradient clock with glossy pearl orbs for the colon (the digits keep clear air around them), and a small red sparkle badge with two lines on its left: the weekday and date with the month in letters, and the city with today's outdoor temperature — e.g. `Среда, 23 декабря 2026` / `Екатеринбург · −6°` (the city comes from the TV's time zone, so for an Ekaterinburg TV it is the weather there).
- **Per-app full-HD wallpapers and clock colours**: focusing an app on the shelf fades in its own 1920×1080 artwork behind the glass (cross-fading between apps, slightly darkened at the top and bottom so the header and shelf stay readable), and the clock, its glow, the pearls' halo and the slab's tint take that app's colours. Under the glass panels the wallpaper is genuinely blurred, not downscaled: each app ships a pre-blurred copy (`<key>_glass.jpg`, a real Gaussian blur of radius 32 px of the full 1920×1080 artwork, sampled at 960×540) with only a gentle edge refraction, so the sharp wallpaper stays in the sky while the slab, shelf and buttons frost it smoothly. Switching apps cross-fades the wallpaper over 0.9 s with a smoothstep curve (old picture stays opaque under the new one, no flash), and wallpapers and their blur copies are decoded ahead of time on a background thread so the focus movement never hitches. Twitch is purple and blue, Google Play is green with colourful play geometry, YouTube Music is a pink/red record, YouTube is all red and crimson (no orange or yellow), and Lampa is black, white and shades of grey with a silver clock. Other apps get a theme derived from their brand colour.
- **Bottom shelf**: Twitch, Google Play, YouTube Music, YouTube and Lampa (Netflix and Prime Video removed from the default shelf), each drawn as a styled tile with the app's real launcher icon (from `artwork/app_icons`, composed by `make_app_icons.py`): Twitch's speech bubble on purple, the Google Play triangle on a pale mint tile, the YouTube Music disc on pink, a white YouTube play mark on a full red tile, and Lampa's rings on grey. The focused tile gets a white glow ring, mint equalizer bars and floating notes, plus a brand-coloured ambient aura.
- **Per-app hover music**: every app has its own calm loop, and the ten original synthesized tracks are clearly different from each other (instruments, tempo and key): Twitch — Sundial (marimba groove, 100 bpm, G major pentatonic), Google Play — Meadow (felt piano + music box, 80 bpm, F major), YouTube Music — Glowstone (bright kalimba and plucks, 120 bpm, A major pentatonic), YouTube — Harbor (plucked harp waltz, 90 bpm, D major), Lampa — Snowfall (sparse glass bells and airy pad, 60 bpm, E minor); other apps get a stable one of the remaining loops (Lantern, Cabin, Clouds). The **Movies and Shows tabs** get their own space loop, **Cosmos** (weightless deep-space ambient: wide pads, sub drone, a soft sonar pulse, breathing solar wind and glittering star-bells, 50 bpm, D Dorian), and the **Search tab** gets **Signal** (a mysterious radar sweep, sparse minor pads, slow scanning pulse and echoing glass notes, 60 bpm, F-sharp minor). The looping WAVs are synthesized circularly and streamed into an AudioTrack as a continuous ring, so the loop is gapless — no audible cut at the restart. The tune fades in while it is focused, cross-fades on a switch, and stays silent while any app plays media; on the Movies/Shows/Search tabs it gives way to the focused shelf app's own tune while the shelf has focus, and to the tab's own loop over the slab.
- **Search tab «Поиск» — inline TMDB lookup on the glass slab**: the fourth tab is a magnifying-glass space scene with a frosted prompt field on the slab. **OK on the field opens the TV's keyboard and typed letters appear right in the slab's line** (a transparent EditText overlays the field, while the canvas draws the query and caret); there is no separate dialog and no jump to Lampa's search page. The keyboard's search/Enter key runs a `search/multi` lookup on TMDB right inside the app and shows up to 12 results as a row of six poster cards (title, year · rating) that scroll with the remote as the focus moves along; OK on a result opens that exact title's card in Lampa (`id`, `media`, `source=tmdb`). While the lookup runs, or when nothing is found or TMDB can't be reached, a quiet note appears under the field; Back puts the keyboard away, then closes the results, then returns to the shelf. Queries go through public TMDB mirrors (`apitmdb.cub.black`, `apitmdb.cubnotrip.top`, `apitmdb.cub.best`) with the user's TMDB key from Home Settings (or the built-in/Lampa key), posters come from Lampa's `tmdbimg.bylampa.online` image mirror and are cached like the history posters, and answers are cached by query and language for the session.
- **Lampa history on the «Фильмы» / «Сериалы» tabs — in space**: Lampa's recently watched titles, read from the history channel Lampa publishes through Android TV's TvProvider, split into films and series by the card type. Both tabs look like open space: **Movies** shows an icy blue/cyan nebula, dense starfield, shooting star, crescent moon and a glowing blue planet limb rising from the top right on a deep indigo frosted slab; **Shows** shows a violet/magenta/teal nebula, a bright star cluster, a ringed planet in the top strip and a violet planet limb at the bottom left on a dark plum slab. A handful of stars twinkle over the open top strip above the glass (a small strip-sized view, so it costs almost nothing), the tab underline and the list title take the space accent, and the Cosmos loop plays. Posters come from Lampa's own TMDB image mirror and are kept in a disk cache (`cacheDir/posters`, up to 120 pictures / 24 MB) so they appear at once after a restart and offline; titles and details are shown below. The row is focusable with the remote: **OK opens that title straight in Lampa**.
- **Screensaver in the same style**: without photos, the idle screen is the glass clock look at rest — the emerald aurora, the frosted slab with the jewel-like emerald clock, pearl orbs and the red date badge (weekday, date, Yekaterinburg temperature), with weather and prices in small frosted capsules below, gently drifting.
- **Fast glass and smooth 60 fps animations on the TV**: the liquid glass is now a fast frosted fill (the pre-blurred wallpaper bitmap + tint + rim + sheen) instead of a heavy AGSL `RuntimeShader` redrawn on every frame. The wallpaper cross-fade animates the alpha of two pre-recorded full-screen GPU layers (no wallpapers redrawn per frame), the top/bottom veils are baked into the wallpaper JPEGs, clock digits and the frosted slab are pre-rendered/cached, and the glass panels swap pre-built `BitmapShader`s without pixel uploads. On Android 12+ the home's layers use GPU hardware layers even on "small memory" TVs (the TCL Smart TV Pro has 2.4 GB RAM, which used to turn them off) — the clock slab is then recorded once and only composited while something moves. Measured on the TCL (Android 14, 1080p UI): rapid app switching went from ~78% janky frames / 94 missed vsyncs to ~5% / 0 missed vsyncs at a steady 60 fps, and the drawer slide to ~4-5% janky with 0 missed vsyncs.
- Russian translations for the new strings (all 29 catalogues), plus the 10 synthesized hover WAVs in `src/app/assets/audio/`.

![The five app themes and the Movies tab](screenshots/themes.jpg)

*Twitch, Google Play, YouTube Music, YouTube and Lampa (grey), plus the emerald Movies tab.*

![Lampa history on the Movies tab](screenshots/movies.jpg)

![Movies tab in space: icy blue nebula, starfield, crescent moon and a glowing planet limb](screenshots/space_movies.jpg)

![Shows tab in space: violet nebula, ringed planet and a planet limb, with the Cosmos loop playing](screenshots/space_shows.jpg)

![Search tab: the inline TMDB prompt field while the TV keyboard is up, typed text shown right in the slab's line](screenshots/search_typing.jpg)

![Search tab: TMDB results on the glass slab, the first result under focus; OK opens it in Lampa](screenshots/search.jpg)

![Search tab: nothing found for the query, with the note under the field](screenshots/search_empty.jpg)

## Repository layout

- `src/` — the Free My TV 2.1.0 source tree (upstream files plus this fork's changes; see `src/README.md` and `src/CLAUDE.md`).
- `build.ps1` — Windows build script without Gradle (`aapt2` → `javac` → `d8` → `zipalign` → `apksigner`, generic config). It expects JDK 17 and Android SDK build-tools 34/platform android-34 in the tools path at the top of the script; adjust that path for your machine.
- `make_hover_audio.py` — synthesizes the ten original hover loops `src/app/assets/audio/hover_1..10.wav` (Cosmos is track 9, Signal is track 10) (numpy only).
- `make_app_backdrops.py` — draws the five original 1920×1080 per-app wallpapers `src/app/assets/backdrops/{twitch,play,ytmusic,youtube,lampa}.jpg` plus the three space scenes `space_movies.jpg` / `space_shows.jpg` / `space_search.jpg` (with the soft dark top/bottom veils baked in) and their blurred frosted-glass copies `*_glass.jpg` (Pillow + numpy only).
- `make_app_icons.py` — composes the styled icon tiles `src/app/assets/icons/*.png` from the real app icons in `artwork/app_icons/` (Pillow + numpy only).
- `mockup*.png|jpg` — the approved design mockups.

## Building on Windows

```powershell
python make_hover_audio.py
python make_app_backdrops.py
python make_app_icons.py
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Out .\FreeMyTV.apk
adb connect <TV-IP>:5555
adb install -r .\FreeMyTV.apk
```

`build.ps1` creates its own signing key at `src/freemytv.keystore` on the first run if it is missing. No keystore, `config.properties` or generated APK is committed to this repository — keep your own key safe, Android only installs updates signed with the same key.

## Notes

- Lampa history requires Lampa (`top.rootu.lampa`) to be installed and publishing its «История» channel on the TV, and the `READ_TV_LISTINGS` permission granted to Free My TV (the same one Continue Watching uses).
- On networks where `image.tmdb.org` is blocked (for example in Russia it resolves to `127.0.0.1`), Lampa writes poster addresses on its own plain-http mirror `tmdbimg.bylampa.online`. The network security config generated by `build.ps1` allows cleartext HTTP for that single host only; poster loading there is restricted to its host and TMDB poster paths, without redirects, and only accepts images within size/time limits.
- The badge's temperature is the current outdoor temperature from Open-Meteo for the TV's city (Yekaterinburg for the `Asia/Yekaterinburg` time zone, coordinates 56.85, 60.6). Weather is refreshed every 30 minutes when the home screen or screensaver is visible.
- The Search tab's TMDB lookup is implemented in `src/app/src/io/freemytv/TmdbSearch.java`. If neither a user TMDB key nor a built-in key is configured, it falls back to Lampa's public key; a 401 from a mirror is reported as `TMDB rejected the key`, other failures as `HTTP <code>`; the mirrors are tried in order on a background thread and answers are delivered on the main thread. OK on a result starts `top.rootu.lampa/top.rootu.lampa.MainActivity` with extras `id` (TMDB id), `media` (`movie`/`tv`) and `source` = `tmdb`.

## Credits and license

Based on [Free My TV](https://github.com/simbasjungles/free-my-tv) by its contributors, MIT License (see `src/LICENSE`). This fork keeps the same license.
