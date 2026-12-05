# TV OS

A calm, ad-free home screen for Android TV, Google TV and Fire TV.

TV OS replaces the stock launcher with a small carousel of your apps, a live
background that is rendered once and then played on the TV's video plane, and a
home screen that stays quiet until you need it. No recommendations, no ads, no
tracking.

> **Fork notice** — TV OS is a modified fork of
> [Lucerra Launcher](https://github.com/itsrajarshi/lucerra-launcher) by Rajarshi
> Ghosh, used under the GNU GPL v3. This fork has its own application id
> (`dev.tvos.launcher`) and installs alongside Lucerra. The Lucerra name and logo
> are not used here. See [NOTICE](NOTICE) for the list of changes.

## Features

- **Carousel dock** — your apps turn in an endless loop; the centred app is the
  selected one. Hold OK (or press the remote's settings button) to move an app,
  see its info, or uninstall it.
- **Live background** — a procedural OpenGL loop rendered once into the TV's
  hardware video encoder, then played on the display's video plane, so the GPU is
  not repainting it every frame. An optional `background.jpg` replaces the loop
  with a still.
- **Sky and weather** — a time-of-day sky with clouds, rain, snow, fog and storms,
  plus current conditions, high and low from Open-Meteo (no API key).
- **Greeting and goodbye** — a greeting when the TV wakes, a goodbye before it
  sleeps. Trigger sleep with the remote's star button or by holding Back on Home.
- **Remote buttons** — an optional accessibility service can capture the star,
  settings, YouTube, Free TV and TV buttons. Every other key passes straight
  through.
- **Profiles** — a greeting name and optional profile photo, stored only on the
  device.
- **Screensaver** — a frosted ambient clock over the same live background and sky.
- **Minimal network use** — weather, optional NASA wallpaper downloads, and two
  loopback connections (Kodi's remote control and the box's own adb for Restart).
  No analytics, no ads, no tracking.

## Requirements

- An Android TV, Google TV or Fire TV device running Android 5.0 (API 21) or newer.
- To build: Android SDK 35 and JDK 17.

## Build

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

For a release build, create `keystore.properties` in `$TVOS_SIGNING_DIR` (default
`~/.tvos-signing`) with:

```properties
storeFile=release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `./gradlew assembleRelease`. Without a release key the build falls back to
the debug key.

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Set TV OS as the home app:

```bash
adb shell cmd package set-home-activity dev.tvos.launcher/.MainActivity
```

If that command is unavailable on your build, press Home and pick TV OS from the
chooser, or run:

```bash
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME
```

To use sleep, wake and the remote-button features, enable the TV OS accessibility
service in **Settings › Accessibility**. To restart the box from the launcher,
enable network debugging (`adb tcpip 5555`) and accept the prompt the first time.

## Configuration

- **Primary apps** — edit `app/src/main/res/values/config.xml`
  (`primary_packages`, `media_packages`, `utility_packages`) to choose which apps
  lead the dock and which are treated as media or tools.
- **Background photo** — put `background.jpg` in the app's files directory on the
  device to replace the live loop with a still.
- **Greeting name** — set during onboarding; it stays on the device.

## Privacy

TV OS has no ads and no tracking. It makes network requests only for weather
(Open-Meteo, plus a monthly city-level lookup through ipinfo.io) and optional NASA
wallpaper downloads. Kodi remote control and the local adb connection are loopback
only.

## Credits

- [Lucerra Launcher](https://github.com/itsrajarshi/lucerra-launcher) by Rajarshi
  Ghosh — the upstream project this fork is based on (GPL-3.0).
- NASA — the bundled wallpapers are public-domain photographs taken aboard the
  International Space Station. See [WALLPAPER-CREDITS.md](WALLPAPER-CREDITS.md).

## License

GNU General Public License v3.0. See [LICENSE](LICENSE).

## Status

A personal project, built and tested on Google TV and Fire TV boxes. Expect rough
edges on hardware it has not run on; issues and pull requests are welcome.
