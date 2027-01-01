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

## Verified on the unit (2027-01-01, `tools/tinysa_probe.py`)

- Windows sees it as **COM3**, USB `VID_0483&PID_5740` (CDC serial, no driver needed). Works at 115200 (baud is ignored by CDC).
- `version` → `tinySA_v1.4-175-g1419a93`, identical to the on-screen version. `info` shows **build time
  Jul 2 2024 14:37:20** (the photo was misread as 19:37:20), board `tinySA v0.3`, STM32F072xB / Cortex-M0.
- Shell behaves as the source said: device echoes the command, replies end `\r\n`, prompt `ch> `,
  a bare `\r` wakes it. Commands answer in 0–30 ms over USB; `data 2` (290 values) took 0.03 s.
- `help` lists exactly the basic-model commands in the table above. It does **not** list `waitscan`
  (wiki/`main` only), confirming the repo's `main` is newer than this firmware. Present on the unit
  but not in my table: `zero`, `test`, `status`, `actual_freq`, `usart`, `usart_cfg`, `line`.
- Power-on state found: `sweep` → `350000000 350000000 290` (**zero-span at 350 MHz, 290 points**),
  running (`status` → `Resumed`), `attenuate` reports 0.
- **`data 2` returns dBm floats directly** (e.g. `-9.906250e+01`), so no scaling is needed for `data`.
  Noise floor at 350 MHz with this setup: about -97 to -100 dBm. Values change in steps of about 0.5–1 dB.
- **Oddity to investigate:** the 290 zero-span values came back in long runs of identical numbers
  (runs of ~20–100). That may mean the trace is slowly updated, partly averaged, or read mid-sweep. It
  matters for using `data` as a time series; the `scanraw` timing test should show whether it is real.

## Timing and streaming results (2027-01-01)

Setup: short antenna on the **high input**, zero-span at 433.9 MHz, no strong signal present (noise floor
only). Scripts: `tools/tinysa_timing.py`, `tinysa_scaling.py`, `tinysa_longscan.py`, `tinysa_progressive.py`.

- **Start-up latency:** every `scanraw` has a fixed ~0.23 s overhead before the first point (about 0.13 s
  with option 1, unbuffered). Short captures (10 to 1000 points) take 0.23 to 0.29 s regardless of count.
- **Sample period:** ~62 µs, about **16,000 samples/s** in zero-span, independent of RBW (3 to 300 kHz).
  30,000 points took ~2.1 s.
- **Long captures stream progressively** (steady ~15,000 points/s, both option 0 and 1), so the app can
  parse incrementally and update live feedback (audio tone) from running averages (e.g. 300 to 700
  samples per update). Option 1 is preferred: it starts ~0.1 s sooner.
- **Option 2 (continuous) does not repeat frames on this firmware:** it sends one frame and waits; any byte
  from the PC returns the prompt. Not needed; do not rely on it.
- **Capture plan:** one `scanraw f f N 1` per swing, with N about 16,000 times the swing length in seconds
  (a 20 s swing is ~320,000 points, ~1 MB). N above 30,000 is not yet tested.
- **Quantization and repeated values:** readings move in ~0.5 to 1 dB steps, and at narrow RBW consecutive
  samples (62 µs apart) are far closer together than the filter settling time (~330 µs at 3 kHz), so long
  identical runs are expected. Averaging many samples reduces quantization, not correlated noise. The
  earlier "stale data" worry is most likely explained by this, not by a fault.
- **Noise floor** (high input, 433.9 MHz): -105.6 dBm at 3 kHz RBW, -103.5 at 10 kHz, -98 at 30 kHz,
  -93 at 100 kHz, -89 at 300 kHz.
- **`scanraw` vs `data 2`** agree at the floor (+0.3 dB mean difference), but that is noise-limited and
  does not verify scaling on a real signal.
- **Wide `scan` is slow:** 290 points over 240 to 960 MHz took 51.5 s (auto RBW). Nothing above about
  -100 dBm was seen in that band with the short antenna. Use narrow spans for anything interactive.
- Lesson: restoring RBW with `rbw auto` is **not** a faithful restore. In zero-span the unit had been at a
  fixed 32 kHz and `auto` picked 621 kHz. The scripts now read the original RBW first and put back that
  exact value (the unit was corrected by hand after the first runs). Always snapshot before changing.

## FM broadcast check on a real signal (2027-01-01)

Setup: 24 in telescoping whip straight onto the **low** input, no pad, `mode low input`.

- **First attempts saw nothing** (flat noise near -100 dBm, no peaks). The unit's own screen then showed
  clear stations (marker 99.325 MHz at -56.0 dBm, floor about -90 dBm). The same scripts then saw the
  stations too, so the antenna was most likely not connected properly during the first runs (not proven).
  Lesson: check the unit's own screen before suspecting the code. `tools/tinysa_trace.py` dumps the live
  sweep and trace read-only for comparison with the screen; `--scan` also compares `scan` output.
- **Serial matches the screen:** `data 2` and `scan` over 88 to 110 MHz both show the stations, strongest
  about -60 to -62 dBm at the analyzer, median about -88 dBm. A marker peak on screen (-56 dBm) reads a few
  dB above the sampled serial values; FM fluctuates several dB between sweeps, so this is not a fault.
- **FM broadcast is wideband, not a steady carrier.** At 104.28 MHz in zero-span: sd 5 to 8.5 dB at 30 kHz
  RBW, mean -69 dBm, peaks near -60 dBm (matching the survey peak). Level rises with RBW (mean -73.2 dBm at
  10 kHz, -70.7 at 30 kHz, -62.6 at 100 kHz), as expected for +/-75 kHz deviation. Run-to-run spread of
  5000-sample means was sd 0.4 dB.
- **`scanraw` vs `data 2` differ by +3.5 dB in mean** on this fluctuating signal. Inconclusive for scaling:
  a steady CW or unmodulated narrowband carrier is needed.
- **Auto attenuation moves by itself (explains the earlier -71 dBm floor).** `attenuate` read 0 dB at most
  times but 30 dB right after a run from a different input/range, and a floor about 28 to 30 dB higher was
  seen whenever it was at 30 dB (the 30 to 300 MHz survey, and the first path-check attempt from the
  high-input state: floors -69/-80 dBm instead of -85/-99, so FM margin fell to 11 dB and NOAA to 3 dB
  and both "failed" even though the stations were there). **Signal levels are referred to the input and
  did not change** (FM peak -58.4 vs -58.9 dBm), only the floor. Pin attenuation (`attenuate N`) for
  sweeps and checks. Attenuation mode (auto vs manual) cannot be read directly; `detect_att_mode` in
  `tools/tinysa_timing.py` infers it by switching to auto and seeing whether the value moves.
- **NOAA Weather Radio check** (162.3 to 162.65 MHz, RBW 10 kHz, 4 scans max-hold, 24 in whip, low input):
  only channel 1 (162.400 MHz) showed, about -89 dBm, +8.5 dB above a -98 dBm median; the other six channels
  were not visible (only the nearest transmitter is strong). Usable as a narrowband, steady candle, but
  much weaker than FM broadcast (+25 dB), so it needs a lower pass threshold.
- The unit was left in low-input mode, 88 to 110 MHz, auto RBW (168 kHz), sweeping.

## Keyed-carrier bench test, HIGH input (2027-01-01)

Setup: Baofeng UV-5RM on GMRS channel 2 (462.5875 MHz nominal), medium power, PTT held with no audio; rubber
duckie antenna, 40 dB pad (RX side), tinySA high input, radio in hand a short distance away. Script
`tools/tinysa_keyed.py`. No-signal floor at 30 kHz RBW, 0 dB attenuation: -117.4 dBm.

- **Carrier found at -42.9 dBm at the analyzer** (48 dB above the scan median), i.e. about -2.9 dBm at the
  antenna terminals with the 40 dB pad. *Correction (see the follow-up below):* the first run reported the
  peak at 462.5748 MHz and I blamed a 27 ppm tinySA crystal error. That was wrong: the 30 kHz filter has a
  flat top about 25 kHz wide, so the max-hold "peak" landed anywhere on it. The true carrier is at about
  462.587 MHz, within 1 kHz of nominal.
- **30 kHz and 100 kHz RBW agree exactly (-42.9 dBm, sd 0.0 to 0.16 dB)** on the keyed carrier: a steady
  narrowband carrier is the right level reference, unlike FM broadcast. Steady to within the ~0.5 dB quantum.
- **10 kHz RBW read -74.9 dBm, 32 dB lower, unexplained.** The signal was steady (sd 0.27) and 47 dB above its
  floor, so it was present. Possibilities: the zero-span centre was a few kHz off the carrier and the narrow
  filter skirt cut it, or the filter is not what `rbw 10` implies. To settle, repeat with a fine scan at 3 and
  10 kHz around the peak. Until then prefer RBW >= 30 kHz for level work at UHF.
- **Internal attenuator: the level moved by 2 to 2.5 dB** (0 dB: -43.4, 10 dB: -45.9, 20 dB: -45.4) though it
  should be referred to the input. So the attenuator steps are not calibrated better than about +/-2.5 dB on
  this unit; keep attenuation fixed within a session and note it.
- **Floor at 10 and 20 dB attenuation read -83.5 dBm** (vs -117.5 at 0 dB). Not explained by attenuation (it
  should rise by about 10 and 20 dB, not 34 and the same for both), and identical at both. It may be a late
  release of the PTT into the floor measurement, or a spur that appears when the attenuator is engaged.
  Repeat with the radio off.
- **Sample rate is not constant.** These captures ran 80000 points in 3.0 s (about 26,700 samples/s) on the
  high input, against about 15,000/s measured earlier. The app must timestamp samples as they arrive, never
  assume a rate. The script now measures the rate per capture.
- **Time alignment is still untested**: the whole capture was keyed, so no keyed-on/off edge was in it. Next:
  start the capture first and key part-way through, and compare the edge time against a second clock.
- **`attenuate auto` on the high input settles at 34 dB** in a 240 to 350 MHz sweep (it was 0 dB on the low
  input in the same range). So auto attenuation depends on the input; never rely on it (see above).
- The unit was left on the HIGH input (antenna is on the high port), 240 to 350 MHz, RBW auto, attenuation auto.

### Keyed-carrier follow-up (same day): what the oddities were

- **10 kHz RBW reading 32 dB low: explained.** The zero-span capture was centred 12 kHz off the true carrier
  (see above), which a 30 or 100 kHz filter hardly notices (flat top) but a 10 kHz filter cuts by about 25 to
  30 dB (its response is -24 to -25 dB at +/-10 kHz). The peak as a function of RBW: 30 kHz 462.5768 (flat
  top), 10 kHz 462.5848, 3 kHz 462.5868 MHz. So the tinySA's frequency axis is good to about 1 kHz at 462 MHz
  and there is no crystal problem. The lesson for the app: locate the carrier with a narrow RBW (or take the
  centre of the flat top) before zero-span work, and do not read the peak frequency off a wide RBW.
- **Floor vs internal attenuation: reproducible, radio unkeyed.** On the high input at 30 kHz RBW the floor is
  -117.5 dBm at 0 dB and -83.5 dBm at both 10 dB and 20 dB (10 kHz RBW: -121.9, then -88.0). It scales with RBW
  (about 4.5 dB per 3x), so it is broadband noise, not a spur, but it is 34 dB above the 0 dB floor and does
  not grow with more attenuation. Treat "any internal attenuation" on the high input as costing about 34 dB of
  sensitivity. Use 0 dB internal attenuation and protect the input with an external pad instead.
- **Level through the attenuator:** the carrier read -43.4/-45.9/-45.4 dBm at 0/10/20 dB, so the reading is
  not referred perfectly; stay on 0 dB internally.
- **`scan` reads about 3 dB lower than `scanraw` on the same carrier** (-45.9 vs -42.9 dBm at 30 kHz; the FM
  test showed `data 2` vs `scanraw` at +3.5 dB). It is a consistent offset between the two paths, so a relative
  bearing is unaffected as long as one path is used. Which is absolutely right is unknown.
- **Timing.** Three captures, beep 2.0 s after the command, the carrier rose 0.395 to 0.481 s after the beep
  (mean 0.43 s, spread 0.09 s). That total includes the operator's reaction (about 0.2 to 0.3 s), the
  handheld's key-up (about 0.1 s) and the speaker latency, so there is no large hidden delay in the tinySA. The
  PC-side arrival time of a sample was 0.07 to 0.18 s later than its index/rate time (consistent with the
  known 0.13 s start-up overhead before the first sample), and the rate was a steady 27,000 samples/s on the
  high input in these runs. So: timestamp sample i as `t_command + 0.13 s + i / rate`, with the rate measured
  per capture, and refine the remaining lag from the swing fit.

## Still unverified / to measure on the unit

1. **Absolute level scaling on a real signal** (compare `scanraw` with the on-screen marker or a known source).
2. **Time alignment:** delay from the command (or first `{`) to the first sample, and whether samples are
   evenly spaced, relative to the phone's gyro clock. Use a keyed Baofeng burst, or the left-right lag fit.
3. **Very large captures** (320,000 points and up): limits, USB stability, how to abort.
4. **Low input** behaviour (only the high input was tested), and out-of-band pickup on the high input.
5. **Level repeatability** on a steady source, and any step when `attenuate` changes or is on `auto`.
6. **Android USB host:** same commands over OTG (throughput is trivial, ~50 kB/s).
7. `help` difference: the unit lacks `waitscan`; the source/wiki may describe behaviour newer than this firmware.
