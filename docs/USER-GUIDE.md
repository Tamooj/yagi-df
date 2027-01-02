# yagi-df field guide

Short, practical notes for taking a bearing. See the [README](../README.md) for what the app is and how to build it.

## Before you go out

1. Charge the phone and the tinySA. The screen stays on during a capture.
2. Mount the phone rigidly on the boom. Landscape works well, with the **back of the phone pointing along the boom**. If the phone is mounted flat with its top edge along the boom, choose that on the Settings tab.
3. Plug the tinySA into the phone (USB-C OTG) and the antenna into its **high** input. The app selects the high input (240 to 960 MHz) for you.
4. Fit a pad (attenuator) in line if a transmitter will be near.

## One-time setup

1. Open the **Settings** tab and tap **Connect tinySA**. Accept the USB permission prompt. The Log shows the firmware version.
2. **Boom offset:** sight along the boom at something whose **magnetic** bearing you know (a distant landmark on a map, or a compass on a tripod). Type that bearing and tap *Set boom offset*. Aim for an offset near 0 by mounting the phone square to the boom. This removes small twists.
3. Choose true or magnetic north and a theme you can read in sunlight.

## Taking a bearing

1. On **Settings** enter the signal frequency in MHz. If you are not sure of it, tap **Find signals**: it sweeps 1 MHz either side and lists the strongest carriers. The strongest is copied into the field.
2. Set the **filter width**. Narrower (10 kHz) rejects neighbouring signals and lowers the noise floor; wider (100 kHz) copes better with a drifting or broad signal. 30 kHz is a good start.
3. Enter the **pad** you have between the antenna and the tinySA in dB. If the pad is on the transmitter instead, enter 0.
4. Enter the **beamwidth** (3 dB width) of your antenna. 65 degrees is the starting value here; a better number comes from measuring your own antenna.
5. Go to **Live** and tap **Start capture**.
6. **Turn slowly and smoothly** on the spot, across the signal, and then back. Sweep at least 90 degrees, centred on where you think the signal is, and pass through it more than once. A full slow circle also works.
7. Use the display and the tone:
   - The **red line** is the strongest bearing so far; in boom-up mode it shows how far you still have to turn.
   - Turn until the red line is straight up and the tone is at its highest.
8. Stop the capture, or let it time out. The result appears in the **Log** tab and a one-line summary on **Live**.

## Reading the result

- **Bearing** is given both magnetic and true. Use the one your map uses.
- The plus-or-minus is optimistic: it only reflects noise in the fit, not reflections or a wrong beam shape.
- Read the warnings. The common ones:
  - *swept only N degrees:* turn further each side of the signal.
  - *signal varied by only N dB:* nothing clear to fit. Check the frequency, the pad and that the source is on.
  - *fit is poor:* reflections, a fluctuating signal or the wrong beamwidth.
- Capture files (levels and headings as CSV) are saved to the app's folder on the phone, under `Android/data/io.github.tamooj.yagidf/files`. A capture is about 0.4 MB per minute. The **Capture sessions to keep** setting (default 20) deletes the oldest beyond that number after each capture. Copy any you want to keep off the phone first.

## The tone

A steady tone whose pitch follows the signal. In **Auto** range the lowest note is a few dB above the noise floor and the highest is the strongest level heard so far; below that it is silent. It is silent until a signal stands clear of the noise. In **Fixed** range it runs from -105 to -40 dBm. Volume and on/off are under Settings.

## Good practice

- Take bearings from **several spots** at least 60 degrees apart. One bearing gives a direction, two give a position, three show how good it is.
- Stand clear of vehicles, fences and buildings. Reflections make a signal appear to come from the wrong way.
- Hold the antenna level and keep your body behind it.
- Check the compass against a known direction now and then, away from metal.

## Troubleshooting

| Symptom | Try |
|---------|-----|
| The app is not offered when the tinySA is plugged in | Open it, Settings tab, **Connect tinySA**. |
| The level sits flat near -86 dBm | The analyzer's auto-attenuator is on. The app sets attenuation to 0 at the start of every capture; use **Prepare** and check the Log. |
| The tone is silent | Sound off in Settings; no signal clearly above the noise yet; or the frequency is wrong. |
| Bearings are consistently off by a fixed angle | Re-do the boom offset. |
| "no GPS fix yet" on Live | True north needs a fix for declination. Wait for a fix, or use magnetic north. |

## Contacts

A contact is one signal you are tracking down. Take a capture; when the fit is good a **Save bearing** button appears on the Live tab. It needs a GPS fix.

- Tap it to add the bearing to the active contact, or start a new one. New contacts are named like `contact-011-jan-01-2027`; rename them any time.
- The **Contacts** tab lists contacts. Open one to edit its name and notes, set a power guess and surroundings, and see each bearing.
- Each bearing keeps its raw stream by default, so it can be refitted later. **Drop raw stream** keeps only the summary.
- With two or more bearings the tab shows a best-guess position and a 90% region, and warns when the bearings cross at a poor angle.
- With a power guess set, each bearing shows a rough distance range. It is a guide only: it depends on the Yagi gain (Settings tab, 6 dBi until measured) and on ground bounce.
- Contacts are kept in the app's `contacts` folder and are not removed by the capture-retention limit.
