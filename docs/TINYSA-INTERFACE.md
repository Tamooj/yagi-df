# tinySA (basic) serial interface — research notes

Target unit: basic tinySA, STM32F072 / Cortex-M0, firmware `tinySA_v1.4-175-g1419a93` (built Jul 2 2024),
read from the device's own version screen. Case marking: +10 dBm RF, 10 VDC max.

**Sources.** (a) tinySA wiki pages *USB Interface*, *Specification* and *PCSW*
(https://tinysa.org/wiki/pmwiki.php?n=Main.USBInterface and siblings), summarized by a subagent;
(b) firmware source on GitHub, `erikkaashoek/tinySA`, branch `main` (`main.c`, `sa_cmd.c`, `nanovna.h`,
`Makefile`), read by a subagent; (c) a web search (changelog, tsapython). Treat everything here as
**second-hand until confirmed on the device**. The source read is current `main`, newer than the
user's July 2024 build, so the command table may differ — run `help` on the real unit.

## Verdict

The features in DESIGN.md are physically possible on this hardware:
remote control of frequency / RBW / attenuation / input port, one-shot and continuous scans, dBm
readings at ~1/32 dB resolution. The one number we do **not** have is the real sample rate during an
antenna sweep. It must be measured on the unit before the sweep-speed coaching is tuned.

## Hardware (basic model, wiki Specification page)

| | Low input | High input |
|---|---|---|
| Range | 100 kHz – 350 MHz | 240 MHz – 960 MHz |
| Input filter | yes | none (no input band filter) |
| Max input | +10 dBm at 0 dB attenuation | +10 dBm without attenuation |

Scanning speed claimed: "over 1000 points/second using the largest resolution filters". Narrower RBW will
be slower; zero-span timing is not documented.
Internal attenuator: `attenuate 0..31|auto`. Mode: `mode low|high input|output`.
USB: VID 0x0483 / PID 0x5740 (CDC serial; no driver needed on PC).

## Shell protocol (firmware source)

- Prompt `ch> `. On connect the device prints `\r\ntinySA Shell\r\n` then the prompt.
- Line ends with **`\r` only** (a bare `\n` is dropped). Device echoes typed characters.
- Max 47 characters per line, max 4 arguments. Unknown command → `<name>?`.
- Replies end in `\r\n`, and the prompt is printed again after every command.
- Baud rate is irrelevant (USB CDC).
- Some commands wait on the sweep thread (up to 5 s per try, `Command timeout` after 4 tries).

## Commands that matter for this app (basic)

| Command | Usage | Notes |
|---|---|---|
| `version` | `version` | one line, e.g. `tinySA_v1.4-175-g1419a93`; use for model/firmware detect |
| `info` | `info` | board name + hw text (`ZS304` on basic), copyright, version, build time, platform |
| `help` | `help` | list of command names on the connected firmware |
| `sweep` | `sweep start\|stop\|center\|span\|cw {Hz}`; `sweep {start} [stop] [points]` | points clamped 20..290; `sweep` alone prints start/stop/points |
| `rbw` | `rbw auto\|3..600` (kHz) | source also accepts down to 0.2; output is actual RBW in Hz |
| `attenuate` | `attenuate auto\|0..31` | no output besides current value |
| `mode` | `mode low\|high input\|output` | select input port |
| `scan` | `scan {start} {stop} [points] [outmask]` | max 290 points; **text** output only when outmask ≠ 0 (bit 1 = freq, 2 = measured, 4 = stored, 8 = temp); lines like `freq level 0.0`; **leaves the sweep paused** until `resume` |
| `scanraw` | `scanraw {start} {stop} [points] [option]` | **binary**; no point cap; option bits: 1 = unbuffered (send each point as measured), 2 = continuous (repeat until the PC sends input); `scanraw f f 1` = one point at f |
| `data` | `data 0..2` | one value per sweep point, text; 0 = temp, 1 = stored, 2 = measured |
| `frequencies` | `frequencies` | integer Hz per sweep point |
| `marker` | `marker {id} on\|off\|peak\|{freq}\|{index}` | ids 1..4 |
| `pause` / `resume` | | `resume N` runs N sweeps then pauses |
| `sweeptime` | `sweeptime 0.003..60` (s) | m / u suffixes allowed on wiki |
| `abort` | `abort [off\|on]` | needed to stop continuous scans |

Not present on the basic firmware (Ultra only): `hop`, `lna`, `restart`, `freq_corr`, `ui`, `usbdisk`,
`decode`, `fwupdate`, `ultra`, `nf`, the `time` command, and others.

## scanraw frame format

```
'{'  then for each point:  'x' <LSB> <MSB>   then  '}'
```
16-bit little-endian value; **dBm = value / 32 − 128** (basic; Ultra uses −174).
No header, no CRLF. Parse by structure (3 bytes per point between the braces), not by searching for
`{`/`}`, because data bytes can equal those characters.
Point spacing: `f_step = (stop − start) / points`; point i is at `start + f_step·i`, so the last point does
not reach `stop` (unlike `scan`, which uses `points − 1` steps).

## What this means for the design

- **Sweep capture.** Best candidate: continuous `scanraw` at a single frequency (or a very narrow
  span) with option 3 (unbuffered + continuous), each point timestamped on arrival. Whether
  `start = stop` yields a clean stream of time samples is plausible but **unverified**.
- **Rate.** At wide RBW the claimed >1000 points/s is ample. At narrow RBW expect far fewer, perhaps
  tens to a few hundred per second (unmeasured). Even 50/s gives ~1000 samples across a 20 s, 180°
  swing. The "slower" coaching and per-direction lag fit stay as designed.
- **Attenuation.** The tinySA has its own 0–31 dB attenuator, controllable from the app. Fix it manually
  during a sweep: in `auto`, a mid-sweep change could step the readings. External pads are still useful
  (they go past 31 dB, and protect the input before the internal stage), so the pad model stays.
- **Port selection.** Use `mode low input` for 2 m and `mode high input` for 70 cm; the high input has
  no band filter, so expect more out-of-band pickup there.
- **Model detection.** `version` and `info` are enough; also accept VID/PID 0483:5740 in the Android
  USB device filter. Do not assume the Ultra's VID/PID or command set.
- **Cleanup.** `scan` leaves the device sweep paused; the driver should `resume` on disconnect.
- **Single-owner serial port.** Close PC tools (tinySA-App, tinysa-saver) before connecting.

## Unverified / to measure on the unit

1. `help` output on the real firmware (compare to the table above).
2. Points per second of `scanraw f f N 3` at RBW 3, 10, 30, 100 kHz, in both inputs.
3. Whether `start = stop` works and yields a flat time series; timing jitter and read latency.
4. Level reproducibility on a steady source, and any step when `attenuate` changes.
5. Exact scaling check: compare `scanraw` dBm to the screen marker on a known signal.
6. `scan` text output when the mask is 2 (is the level in dBm or ×10?). The source comment says "raw
   data is in logmag*10 format", the code returns the value unchanged; resolve on the device.
7. Behaviour of continuous `scanraw` and how to stop it cleanly (`abort on`, or any byte from the PC).
