# Yagi DF — Design Notes

Working name: **yagi-df**. An Android app for locating RF noise sources (and transmitters) with a
hand-held directional antenna and a tinySA spectrum analyzer.

Status: the core library, the tinySA driver and a single-station capture app work (see the README); station capture, triangulation and the map are still to come. The rest of this document is the original design and is not yet updated for what was learned while building. Facts marked **(verify)** come from memory or web
summaries and must be checked against the tinySA docs / the user's own unit before we rely on them.

## 1. Goals

- Take a series of bearings + signal strengths from several GPS positions and estimate where the
  source is, **with an honest uncertainty region** (not just a point).
- Cheap, simple, field-friendly. Target user: any ham with a tinySA and a home-built Yagi.
- Works with *any* directional antenna that has more than a couple of dB of gain, provided it has been
  **characterized** (a stored pattern profile).
- Relative measurements only. This is a direction finder, not a field-strength meter.

## 2. Non-goals

- No SDR support in this project. A separate SDR-based system may follow; it is not a parallel
  development path here. (We only keep the signal-source boundary clean — see section 5.)
- No transmit features. The app only receives.
- No absolute gain / EIRP measurement, no regulatory-grade measurement.
- No Doppler / phase / multi-channel DF.

## 3. Core concepts

| Term | Meaning |
|------|---------|
| **Station** | One position (GPS fix + accuracy) where readings are taken. |
| **Sweep** | At a station, rotate the antenna through an arc/circle while logging (relative angle, dB). |
| **Reading** | One timestamped (angle, frequency, dBm) sample inside a sweep. |
| **Profile** | Stored measured pattern of one antenna: relative dB vs. angle, per plane, per band. |
| **Reference antenna** | Any consistent antenna used for relative gain; profiles record which one. |
| **Fix** | Estimated source location + uncertainty region from all stations. |

## 4. Estimation approach

Likelihood grid, not hard geometry. Work in a local metric frame (east/north metres around the first
station; flat-earth is fine at these ranges). For each candidate cell, sum log-likelihoods:

1. **Bearing term** — per station, the bearing is found by sliding the stored antenna pattern over the
   sweep's (angle, dB) samples (maximum-likelihood fit). Fit quality (curvature) gives the bearing sigma.
   Before a profile exists, fall back to a Gaussian lobe with sigma ≈ beamwidth / 2.35.
2. **Signal term (weak)** — relative readings between stations constrain distance:
   `d1/d2 = 10^((S2 − S1) / (10 n))`, n = path-loss exponent (2–4). Wide sigma (~6–8 dB) for shadowing
   and multipath. With 3+ stations, source power and n can be fitted. Cap max range.
3. **Robustness** — down-weight outlier bearings (reflections) using a robust loss or RANSAC; flag
   stations that disagree. Warn on poor geometry (near-collinear stations, near-parallel bearings).
4. **Output** — heat map, best point, 90% region (the "lozenge"), plus a plain least-squares
   intersection with error ellipse as a cheap sanity check.

Notes:
- Front/back ambiguity (180°) is resolved from the pattern's back lobe if the profile has it, else by
  the user's confirmation or the signal term.
- Use gyro-integrated rotation for relative angle during a sweep (stable over seconds); anchor to the
  compass only for absolute heading, with magnetic declination applied. Compass quality near a metal
  boom is poor, so heading from the compass should carry a large sigma unless the user overrides it.

## 5. Architecture

```
app/        Compose UI, permissions, USB, sensors, storage
core/       pure Kotlin, no Android deps: geometry, pattern model, likelihood grid,
            sweep fitting, profile fitting, simulator           <- unit tested on the PC
driver/     SignalSource implementations
```

`SignalSource` is the one seam. Every source emits the same sample:

```
Sample(timestampNanos, frequencyHz, levelDbm, sourceId, quality)
```

Implementations: `Simulated` (tests), `Manual` (typed-in dB), `TinySaSerial` (real).

**SDR compatibility note:** nothing SDR-specific is planned. Because the core consumes only timestamped
`Sample`s and per-source lag is a fitted parameter, a later driver (RTL-SDR via OTG) would not require
core changes. If an SDR variant is built, it is a separate app/system that reuses `core/`, not a second
path inside this one. Never add code now for a receiver we are not building.

## 6. Antenna profile and calibration

Calibration flow (test source: handheld on a tripod, upright, with the dual-band vertical, ~100 m,
clear line of sight, source elevated):

0. **Test setup step** — the app asks for the full signal chain and stores it with the profile:
   source radio + power setting, source antenna, distance and height; cable loss; any **inline
   attenuator** (e.g. the user's 40 dB pad: value, measured vs nominal, and whether it is on the
   receive side or the transmit side); tinySA attenuation (auto/manual) and input port (low/high).
   From this the app predicts the level at the analyzer input and checks headroom at both ends:
   peak well under the input limit (case marking says +10 dBm on the user's unit), and the weakest
   part of the sweep (back lobe, 20 dB+ below peak) comfortably above the noise floor. It recommends
   adding or removing attenuation. A fixed attenuator does not change the normalized pattern, so it
   is recorded, not compensated, provided readings stay in the analyzer's linear range.
   Safety: a pad on the transmit side must be rated for the radio's full power; warn the user.
   **Pad placement (feature requirement).** Inline pads (e.g. the user's 40 dB) can go in either or
   both places, in calibration; in the field only the receive side is possible:
   - **RX side (recommended)** — between the DF antenna and the tinySA. Allowed in calibration and in
     field sessions. Its purpose is to protect the analyzer's input (+10 dBm limit on the basic model),
     so this is the placement the docs and defaults steer people toward.
   - **TX side (permitted, discouraged)** — between the test radio and its antenna. Calibration only
     (the field source is an unknown noise source). Usable together with an RX pad, or instead of one.
     Kept because real setups differ and it can be the most convenient place (e.g. a quick-connect
     reference dipole on the radio's BNC). The app allows it without blocking or nagging.
   - Neither, one, or both; modelled as a list of pads per side. Each pad: name, nominal dB, optional
     measured dB, optional power rating.
   - **RX-side attenuation is compensated per reading:** stored *separately* from the raw level,
     per sweep, changeable between stations or mid-session: `effectiveDbm = rawDbm + rxPadDb`. Raw
     data is never altered, so a wrong pad value can be corrected later.
   - **TX-side attenuation is session metadata:** constant for the whole calibration, it does not
     change the pattern shape. It is used for the link-budget prediction and safety checks only.
   - Keep the same RX pad in place for both the reference pass and the Yagi pass, so its (slightly
     frequency-dependent) loss cancels in the comparison.
   - The app keeps a small library of the user's pads. Measured values matter most for the
     signal-strength term (levels compared across stations); the bearing fit only needs shape.
   - **TX-side caveats.** These go in the **user guide**, not in pop-ups. The UI shows at most a
     small, non-blocking note next to a TX pad ("see guide: TX-side pads"). The one thing that stays
     an on-screen warning is the predicted level at the tinySA input exceeding its limit, because that
     is hardware protection and applies to either placement.
     - A TX pad absorbs almost all the radio's power (5 W in → ~5 W heat for a 40 dB pad), so it must
       be rated for continuous use at that power; warn if the rating is missing or too low.
     - With a large TX pad, the radio's own case/feedline leakage can rival the attenuated antenna
       signal and distort the measured pattern. Warn above ~30 dB TX attenuation; optionally offer a
       leakage check (swap the source antenna for a dummy load and see whether any signal remains).
     - TX pad plus RX pad together can push the signal toward the noise floor; the headroom check
       must include both.
   - Prompts: ask for the current pad configuration at session start and whenever the level pegs
     (suggest adding RX attenuation) or sits near the noise floor (suggest removing one). A forgotten
     pad silently costs its full loss in sensitivity, so a suspiciously low level triggers a reminder.
   - The profile records the pad configuration used when it was calibrated; the normalized pattern
     does not depend on it, so the profile stays valid with or without pads in the field.
1. Reference pass: measure the reference antenna, then swap in the Yagi at the same spot.
2. Sweep ±90° (or full 360° to capture front-to-back), left-right and back, several passes.
3. Rotate 90° about the boom and repeat (second plane / cross-polar).
4. App fits boresight, builds the pattern table, computes -3 dB / -10 dB widths, front-to-back,
   sidelobes, repeatability score, and per-direction latency offset.
5. Measure the reference again at the end: any difference is source drift, shown as an uncertainty.

Profile (JSON, versioned, shareable): `name, schemaVersion, date, bands[{freq, patterns[{plane, angleDeg[], relDb[]}]}],
beamwidth3dB, frontToBack, polarization, reference{name, gainDbi?}, gainDbr, cableLossDb, quality, notes`.
The normalized pattern is independent of the reference antenna; only the gain figure depends on it.

As implemented (schema version 1; `core/.../Profile.kt`): `schemaVersion, name, date, kind, polarization,
reference{name, gainDbi}, gainDbr, bands[{centerMHz, minMHz, maxMHz, patterns[{plane, crossPol, notes, angleDeg[],
relDb[]}]}], setup{sourceRadio, sourcePowerSetting, sourceAntenna, distanceM, sourceHeightM, cableLossDb,
tinySaInput, tinySaAttenuation, pads[{side rx|tx, name, nominalDb, measuredDb, powerRatingW}]},
quality{passes, repeatabilityDb, referenceDriftDb, lagSec}, notes`. Beamwidths and front-to-back are not stored;
they are computed from the pattern so they cannot disagree with it. One file per antenna; the file name comes
from the name and date.
Patterns drift with frequency for narrowband home-built antennas, so a profile is valid only near its
calibrated band, and the app should say so.

## 7. tinySA interface

Researched (wiki plus firmware source); details and the verification list are in
[docs/TINYSA-INTERFACE.md](docs/TINYSA-INTERFACE.md). Verdict: feasible on the basic model. The real
sweep sample rate has since been measured on the unit: about 16,000 samples/s in zero-span from a
single long `scanraw`, with ~0.2 s start-up, streamed progressively (see the file). The bullets below are the older
pre-research notes; where they disagree with that file, the file wins.

- Serial-over-USB (CDC), text command shell. Android host mode plus a USB-serial library. OTG cable.
- Likely useful commands: `version`, `sweep`, `scan`, `scanraw`, `rbw`, `frequencies`, `data`, `marker`,
  `attenuate`. Basic vs Ultra differ in commands and range. Detect via `version`.
- Open question: achievable sample rate in zero-span vs narrow `scan`; this limits sweep speed.
- Open question: level offsets/cal and the exact input range used for UHF on the basic model.
- Safety: stay well under the input limit; do not transmit near the analyzer; use attenuation up close.

## 8. UX principles

- One-handed, sunlight-readable, big buttons, works with gloves. Offline by default.
- **Audio feedback** — pitch tracks signal strength, so you can hunt with eyes on the road/antenna.
- **Log raw data, derive results.** Store every raw sample so algorithms can be improved and old
  sessions re-processed. Sessions exportable (CSV/GPX/KML), imports for replay.
- Show confidence everywhere: GPS accuracy, bearing sigma, fit quality, "weak geometry" warnings.
- Near-field: prompt to add attenuation when the level pegs.
- "No signal" sanity check: if a sweep shows only flat noise (level near the floor, rising with RBW like
  noise, no lobe), say so plainly ("no signal above the noise: check the antenna connection, input port
  and frequency") instead of fitting a meaningless bearing. Found the hard way during bench testing.
- Unit tests plus a simulator with noise, multipath-style outliers and bad geometry, so accuracy claims
  are measured before field use.

## 9. Risks

| Risk | Mitigation |
|------|------------|
| Phone compass corrupted by boom/electronics | Gyro-relative sweeps; manual override; larger sigma |
| Reflections give false bearings | Robust fitting, multi-station consensus, signal-term sanity check |
| tinySA sweep too slow for a swing | Measured ~16 kS/s in zero-span, so not a risk; keep the latency fit and averaging |
| Source/pattern drift between passes | Bracketed reference, repeatability score |
| Body/ground affect the pattern | Calibrate the way you hold it; tripod; repeat passes |
| USB host reliability on Android | Reconnect handling, early hardware test |
| tinySA auto attenuation moves by itself (0 and 30 dB seen), raising the noise floor by the same amount | Pin attenuation (`attenuate N`) for sweeps and path checks; record it per sweep; never rely on `auto` |
| App run from an unexpected tinySA state (wrong input, range, RBW, attenuation) | Every procedure sets all the settings it depends on, and snapshots/restores what it changes |

## 10. Punch list

Order matters; each step has a "done when".

**Phase 0 — Prep (before code)**
- [x] Read the tinySA USB command docs; capture `help` / `version` from the user's own unit.
      (Done 2027-01-01; timing measured too, see docs/TINYSA-INTERFACE.md.)
      *Done when:* command table for the user's model is written down.
- [ ] Skim the Hackaday tinySA-on-Android project and SDR Direction Finder UX for ideas.

**Phase 1 — Core (PC-testable Kotlin, no Android)**
- [x] Local metric frame, bearing/geometry utilities, least-squares intersection (rms residual and
      crossing angle reported; a proper error ellipse is still to do).
- [x] Simulator: sources, noisy bearings, outliers, signal model. *Done when:* tests reproduce known fixes.
- [x] Likelihood grid with bearing term; 90% region extraction.
- [x] Signal-strength term (relative-distance ring) and combined fix. (Implemented and exercised by the
      simulated-sweep tests; no isolated test of the signal term yet.)
- [ ] Robust/outlier handling and geometry-quality warning. (Outlier mixture done and tested; the
      weak-geometry *warning* is not surfaced yet, though `minCrossingAngleDeg` is computed.)

**Phase 2 — Pattern and calibration (core)**
- [x] Pattern model and profile JSON (read/write, versioned): `Profile.kt`, `Json.kt` (dependency-free),
      `ProfileTest`. Human-readable `name` and `notes` per profile and per pattern cut; safe file names
      (`pvc-yagi-a_2027-01-01.json`); unknown fields ignored; newer schemas refused with a clear message;
      bands with out-of-band detection; an ASSUMED Gaussian stand-in profile for use before a calibration.
- [x] Sweep fit: slide pattern over (angle, dB) samples → bearing + sigma. Gaussian fallback.
- [x] Profile builder from calibration passes (boresight, widths, F/B, repeatability, lag fit):
      `Calibration.kt` (`CalibrationBuilder`, `CalPass`, `CalibrationResult.toProfile`). Per-pass lobe centre
      (centroid of the top 6 dB), lag from the opposite centre shift in the two sweep directions (needs timing),
      per-pass peak normalization (cancels source drift), median per angle bin, small gaps interpolated.
      Reports warnings in plain language: rear not swept (F/B unknown), lag not measured, single pass,
      scatter, drift, weak signal. Recovered in tests: bearing within 1 deg, lag within 0.08 s of 0.3 s,
      3 dB width within 4 deg, F/B within 2 dB. Also fixed `frontToBackDb` to use the strongest rear lobe.
      *Done when:* simulated calibration recovers a known pattern within tolerance.

**Phase 3 — Android shell, manual input**
- [x] **Dev telemetry (temporary, `devlog/`)**: the phone streams readings and log lines over the LAN to a
      listener on the PC so Claude Code can read them as they arrive during development. Unauthenticated plain
      TCP by the owner's choice (isolated home LAN, run by hand, removed from release builds); kept as a
      self-contained folder and Gradle module, possibly its own repository later. Listener
      `devlog/listener/devlog_listener.py` (stdlib only, one JSON object per line, files in `devlogs/`, adds
      receive time for clock-skew); client `devlog/.../DevLogClient.kt` (`java.net` only, never blocks, bounded
      queue, reconnects). 5 listener tests + 4 client tests; verified end to end on loopback. Still to do: wire it
      into the Android debug build (INTERNET permission, debug-only dependency).
- [x] Android project (`app/`, AGP 9.4.1, minSdk 30) with a **sensor check** screen: GPS, rotation-vector heading
      (top edge and back of the phone, magnetic plus declination), game rotation vector, gyro, measured rates,
      and the dev stream. Installed and verified on a Galaxy S25+ (Android 17). Measured on the phone:
      compass, game-rotation and gyro each deliver about 47 updates/s at SENSOR_DELAY_GAME (hardware allows
      200/s); GPS about 1 fix/s, +/-11 to 14 m indoors; compass accuracy flag at its best; delivery to the PC
      15 to 40 ms; the phone clock is steady to within a few ms but 1.41 s behind the PC (irrelevant for
      phone-only timing, relevant when correlating logs). Upright on the handle tracked slightly better than flat.
- [ ] GPS station capture, declination applied to bearings, gyro-relative sweep capture.
- [ ] Station list, local north-up plot with wedges and heat map, manual dB entry.
- [ ] Session storage with raw samples, CSV/GPX/KML export.
      *Done when:* a full session can be run with typed-in readings and produces a fix on the phone.

**Phase 4 — tinySA driver**
- [ ] USB serial connect, model detection, `SignalSource` implementation, reconnect handling.
- [ ] Frequency/RBW/attenuation control from the app; sample-rate characterization.
- [ ] Audio-tone feedback. *Done when:* live signal drives a sweep with sensible readings.
- [ ] Path check (section 12): candle catalog, scan/pass logic, result recorded in the session setup.
      *Done when:* it passes on FM with the whip on the low input and reports "no signal" with the antenna off.
      (PC prototype `tools/tinysa_pathcheck.py`: passes on FM, +26.5 dB, and NOAA, +8 dB, with the 24 in
      whip on the low input. The antenna-off "no signal" case is still to be checked.)

**Phase 5 — Calibration UI and validation**
- [ ] Guided calibration flow and the antenna library (reference vs directional entries).
- [ ] User guide section on pads/attenuation: RX side preferred (protects the analyzer); TX-side
      caveats (continuous power rating, case/feedline leakage above ~30 dB, combined headroom,
      optional dummy-load leakage check).
- [ ] Field validation against a known source (handheld on a tripod, known coordinates); record error
      against predicted uncertainty. *Done when:* predicted 90% region contains the truth ~90% of trials.

**Phase 6 — Maps**
- [ ] osmdroid/MapLibre with OSM tiles, offline tile cache, overlay of stations, wedges, heat map, fix.
- [ ] KML export polish, map-based session review.

**Later / maybe**
- [ ] Profile sharing format and a small public library of homebrew Yagi profiles.
- [ ] Separate SDR-based system reusing `core/`.
- [ ] Multi-frequency profiles, elevation cuts.

## 11. Open questions

- tinySA model: **basic** (STM32F072 / Cortex-M0, firmware `tinySA_v1.4-175-g1419a93`, built Jul 2 2024,
  from the version screen; confirm with the `version` command). Case marking: +10 dBm RF max, 10 VDC max.
  Still open: which bands matter most for the noise sources.
- Real sweep rate in zero-span / narrow scan on the user's unit.
- Preferred map library after trying osmdroid vs MapLibre.
- Licence for the repo (the user's other projects are public).

## 12. Path check (canned known-signal test)

A quick, repeatable "can the analyzer see something that must be there?" test, run alongside the
calibration tests and offered at the start of a session. It proves the **signal path is alive**
(input port, antenna, connectors, pad, frequency window). It does **not** prove level accuracy.

- **Candle catalog**, editable per region (broadcast allocations differ by country):
  - Low input (up to ~350 MHz): **FM broadcast** 87.5–108 MHz (wideband, ubiquitous; expect 15–25 dB
    above the floor on a whip; use RBW ~100 kHz); **NOAA Weather Radio** 162.400, .425, .450, .475, .500,
    .525, .550 MHz (7 channels, 25 kHz apart, narrowband and continuous, but usually only the nearest
    transmitter is strong; use RBW ~10 kHz; about 8 dB above the floor was seen on a 24 in whip, so the
    pass threshold must be lower than for FM); **AM broadcast** 530–1700 kHz (optional, needs a suitable
    antenna; a whip is poor).
  - High input (240–960 MHz): no universal candle. Candidates depend on location: UHF TV 470–608 MHz,
    cellular downlinks ~700–900 MHz (steady but wideband), or an active test with the user's own
    Baofeng (e.g. 433/446 MHz). Users can add their own candles, and the app can remember which ones
    worked at which place.
- **Method:** set the input port, scan each candle band a few times (max-hold), take the median as the
  floor, find the strongest peak(s). Pass when a peak sits at least N dB above the floor (N per candle).
  Report which candle, at what frequency and level, and the input/pad/antenna used. If nothing shows:
  "no signal above the noise: check the antenna connection, input port and frequency".
- **Health tracking:** remember the last good candle level for the same antenna/pad/location. A
  large drop (for example 10 dB) suggests a loose connector, a damaged antenna or a forgotten pad.
- **Use in sessions:** record the result in the session setup next to the input port and pad, so later
  readings can be interpreted.
- **Not a scaling reference:** FM broadcast is wideband (+/-75 kHz) so its level fluctuates and rises with
  RBW; use it for presence, not for level accuracy. Scaling needs a steady unmodulated narrowband carrier.
