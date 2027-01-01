# yagi-df

An Android app for finding the direction of a radio signal, or an RF noise source, with a hand-held directional antenna, a [tinySA](https://tinysa.org) spectrum analyzer and the phone's own compass and GPS.

You hold a Yagi, turn on the spot, and the app draws signal strength against compass bearing as you sweep. It fits the sweep against the antenna's beam shape and gives you a bearing. Take bearings from several spots and the lines cross on the source.

> **Status: early, but working.** Single-station bearings are validated on a keyed handheld radio at 20 to 30 m (within about 3 degrees of the true bearing). Station capture, triangulation on a map and offline tiles are designed but not built yet. Expect rough edges.

**Receive-only.** Nothing in this project transmits.

## Why

Hunting a noisy power line, a faulty charger or a stuck transmitter usually means waving an antenna around and guessing. A cheap directional antenna, a cheap analyzer and a phone already contain everything needed to do it properly: the phone knows where it points and where it is, and the analyzer knows how strong the signal is. This app just lines the two up in time and does the arithmetic honestly, including how uncertain the answer is.

It is built for a home-made antenna (a wire-and-PVC Yagi), so it assumes nothing about the antenna except its measured beam shape.

## What you need

- An Android phone (Android 11 or newer) with a compass and gyroscope. Developed on a Samsung Galaxy S25+.
- A **tinySA** (basic) plugged into the phone's USB port with a USB-C OTG cable. Developed against firmware `tinySA_v1.4-175`. Other tinySA models are untested.
- A directional antenna for the band you care about (developed with a hand-made Yagi for about 450 MHz).
- The phone rigidly mounted on the antenna boom, so that the phone and the boom turn together.
- **A pad.** The tinySA input tolerates at most +10 dBm. Keep an attenuator in line whenever a transmitter is nearby (see *Safety*).

## How it works

1. The app puts the tinySA into a known state (input HIGH, attenuation 0, a chosen filter width) and runs back-to-back zero-span captures at your signal frequency, about 15 to 29 thousand readings a second.
2. Those are averaged down to 100 per second, with a timestamp on the same clock as the phone's rotation-vector sensor, so signal and heading line up to a few milliseconds.
3. As you turn, the strongest level seen in each 5 degree bin is drawn on a polar plot, and a tone rises in pitch with signal strength so you can aim without looking.
4. When the capture ends, the app slides the antenna's beam pattern over the recorded heading-against-level curve, solves for the bearing and the level offset, and searches a small timing delay between analyzer and compass. It warns you when the sweep was too narrow, the signal too flat or the fit poor.

The maths lives in a plain Kotlin library, [`core/`](core), with no Android dependencies and a full test suite, so it can be developed and tested on a PC and reused with other receivers later.

## Using the app

The app opens on the **Live** tab. There are three tabs.

**Settings** (set up once)
- **Connect tinySA**, then set the signal frequency, capture time, pad (dB), assumed beamwidth and filter width (10, 30 or 100 kHz).
- **Find signals** sweeps 1 MHz either side of the frequency and lists the carriers it sees, so you can tell a drifting signal from a neighbour.
- **Boom offset:** point the boom at something whose magnetic bearing you know and enter it, to remove any twist of the phone on the boom.
- App settings: theme (dark, sunlight, light), sound, volume, tone range, plot mode, true or magnetic north.
- **Tools:** sensor check, swing recorder, tinySA link and the development data stream.

**Live**
- A polar plot of the strongest level seen at each bearing. In *boom-up* mode the plot turns so the boom always points to the top. The **white** line is where you point now, the **red** line is the strongest bearing so far. In *north-up* mode the plot is fixed and the white line turns.
- Your current heading (bottom left) and current level in dBm with the peak (bottom right).
- **Start / Stop capture.**
- The tone: the highest note is the strongest level heard so far, the lowest is a few dB above the noise floor, and it stays silent below that. The range adapts to the site, so it works whatever the noise floor is.

**Log**
- Messages, the fitted bearing with warnings, and where the capture files were saved.

A fuller field guide is in [docs/USER-GUIDE.md](docs/USER-GUIDE.md).

## Building

You need a JDK (21 or newer), the Android SDK, and `adb` for installing.

```
./gradlew test                # the core library's tests, on the PC
./gradlew :app:assembleDebug  # the app: app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Set `sdk.dir` in `local.properties` (not committed) if Android Studio hasn't done it for you. The USB serial driver is [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android), pulled from JitPack.

## Saved settings and their tests

Every value the app remembers between runs is declared once, in [`core/.../Prefs.kt`](core/src/main/kotlin/yagidf/core/Prefs.kt), with a sample value. The tests in `PrefsTest` then write each sample, read it back, check the defaults, check that no two values share a key, and simulate closing and reopening the app. A further test fails if any app code saves settings any other way. To remember a new value, add it to `Prefs` and read and write it through that entry; the tests pick it up automatically.

## Safety

- **The tinySA input is damaged by more than +10 dBm (and 10 VDC).** A handheld radio keyed a few metres from an antenna can exceed that. Keep an attenuator between the antenna and the analyzer, or on the transmitter, whenever one is nearby. The app stops a capture by itself if the analyzer sees more than -5 dBm.
- **Never transmit near the analyzer** and never connect a transmitter to it.
- The app never saves anything in the analyzer. Its driver refuses `saveconfig`, `clearconfig`, `reset` and `dfu` (there is a test for it). Settings the app changes are lost when you power-cycle the tinySA.
- Transmit only where your licence allows. Test signals in this project were on a licensed service.

## Repository layout

| Path | What |
|------|------|
| `core/` | Pure Kotlin/JVM: bearing fit, locator, tinySA driver, antenna pattern and profile schema, simulator. Tested on the PC. |
| `app/` | The Android app. |
| `devlog/` | **Development only:** a tiny telemetry link from the phone to a PC listener, used to debug in the field. Off by default; remove before release builds. |
| `tools/` | Bench scripts used while characterising the analyzer. |
| `docs/` | [tinySA interface notes](docs/TINYSA-INTERFACE.md) and the [user guide](docs/USER-GUIDE.md). |
| `DESIGN.md` | Design notes and estimation approach. |

## The development data stream

The app can stream raw sensor and capture data to a listener on the same network, which is how the timing and heading behaviour was analysed. It is **plain, unauthenticated TCP** meant for a private network while developing. It is off unless you turn it on under Tools, and the listener is a small Python script, `devlog/listener/devlog_listener.py`. Do not use it on a network you do not trust. It will be removed from release builds.

## Roadmap

- Station capture with GPS, and triangulation with an uncertainty region from several bearings.
- A map view, with offline tiles, showing bearing lines and the uncertainty region.
- Measured antenna profiles, built from step-and-stare runs, instead of an assumed beam shape.
- A band survey to find carriers automatically.

## Licence

GNU General Public License, version 3. See [LICENSE](LICENSE). You are free to use, study, change and share this software, and if you distribute a modified version it must stay under the same licence with its source available.
