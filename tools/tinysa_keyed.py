"""Keyed-carrier bench test on the HIGH input: find a handheld's carrier, then measure it.

Usage:  python tools/tinysa_keyed.py COM3 --pad 40 [--freq 462587500] [--dry]

You key the radio (PTT, no speaking) when you hear a HIGH beep and release at the LOW beep. Steps:
  A  find the carrier near --freq (max-hold scan while keyed)
  B  capture ~5 s of zero-span at the carrier for RBW 10, 30, 100 kHz (level should be similar for a
     narrowband carrier; its stability and keyed duration are reported)
  C  repeat at RBW 30 kHz with the internal attenuator at 0, 10, 20 dB (level is referred to the input,
     so it should not change; the floor should)
--pad is REQUIRED: the external attenuator in front of the tinySA (dB) that protects its +10 dBm input.
--dry prints the plan, runs the setup and floor measurement, and exits without asking you to key.

Sets `mode high input` (left on HIGH afterwards; the mode cannot be read back over serial). Restores the
sweep range, RBW and attenuation (auto vs manual is detected). Never saves configuration.
"""
import argparse
import os
import statistics
import sys
import time

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import (Shell, detect_att_mode, detect_rbw_mode, read_att,  # noqa: E402
                           restore_att, restore_rbw)

try:
    import winsound
except ImportError:          # not Windows
    winsound = None

SAMPLES_PER_S = 16000
CAPTURE_S = 5.0


def beep(kind, quiet):
    if quiet:
        return
    if winsound:
        if kind == "key":
            winsound.Beep(1800, 500)
        else:
            winsound.Beep(500, 500)
    else:
        print("\a", end="", flush=True)


def parse(rows):
    out = []
    for r in rows:
        p = r.split()
        try:
            out.append((float(p[0]), float(p[1])))
        except (ValueError, IndexError):
            pass
    return out


def floor_level(sh, f):
    vals, _, _ = sh.scanraw(f, 6000, 1, timeout=30.0)
    return statistics.fmean(vals), statistics.pstdev(vals)


def analyse(vals, floor_mean, rate, margin_db=12.0):
    """Return dict about the keyed interval in a capture (smoothed threshold, edges, steady interior).

    `rate` is the measured samples/s of THIS capture (it varies: ~16k/s and ~26k/s were both seen).
    """
    SAMPLES_PER_S = rate
    win = max(8, int(0.01 * rate))               # ~10 ms
    cs = [0.0]
    for v in vals:
        cs.append(cs[-1] + v)
    sm = [(cs[i + win] - cs[i]) / win for i in range(len(vals) - win)]
    thr = floor_mean + margin_db
    idx = [i for i, v in enumerate(sm) if v > thr]
    if not idx:
        return None
    i0, i1 = idx[0], idx[-1] + win
    trim = int(0.3 * SAMPLES_PER_S)
    a, b = i0 + trim, i1 - trim
    if b - a < SAMPLES_PER_S // 2:
        a, b = i0, i1
    core = vals[a:b]
    return {
        "start_s": i0 / SAMPLES_PER_S, "keyed_s": (i1 - i0) / SAMPLES_PER_S,
        "mean": statistics.fmean(core), "median": statistics.median(core),
        "sd": statistics.pstdev(core), "min": min(core), "max": max(core), "n": len(core),
    }


def keyed_capture(sh, f, label, quiet):
    n = int(CAPTURE_S * SAMPLES_PER_S)
    print(f"   {label}: KEY NOW (high beep) ...", flush=True)
    beep("key", quiet)
    vals, times, total = sh.scanraw(f, n, 1, timeout=60.0)
    beep("release", quiet)
    rate = (len(times) - 1) / (times[-1] - times[0])
    print(f"   captured {n} points in {total:.2f} s ({rate:.0f} samples/s); RELEASE (low beep)", flush=True)
    time.sleep(2.5)
    return vals, rate


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("port")
    ap.add_argument("--pad", type=float, required=True, help="external attenuator in front of the input, dB")
    ap.add_argument("--freq", type=int, default=462_587_500, help="expected carrier, Hz (GMRS ch 2)")
    ap.add_argument("--dry", action="store_true")
    args = ap.parse_args()
    if args.pad < 20:
        print("Refusing to run: use at least 20 dB of pad between a transmitter's antenna and the tinySA input.")
        return 2
    f = args.freq
    print(f"Plan: carrier near {f / 1e6:.4f} MHz on the HIGH input, external pad {args.pad:g} dB (RX side).")

    with serial.Serial(args.port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = detect_rbw_mode(sh)
        att_found = read_att(sh)
        base_att = detect_att_mode(sh)
        print(f"snapshot: sweep {start} {stop} {pts}, rbw {'auto' if base_rbw is None else f'{base_rbw:g} kHz'}, "
              f"attenuation {att_found:g} dB ({'auto' if base_att is None else 'manual'})")
        try:
            sh.cmd("mode high input")
            sh.cmd("attenuate 0")
            sh.cmd("rbw 30")
            fl_mean, fl_sd = floor_level(sh, f)
            print(f"no-signal floor at {f / 1e6:.4f} MHz, rbw 30 kHz, att 0: mean {fl_mean:.1f} dBm, sd {fl_sd:.2f}")
            if args.dry:
                print("dry run: stopping before asking you to key the radio.")
                return 0

            print("\n== A. find the carrier (key now, hold ~5 s, no speaking)")
            hold = None
            t_end = time.monotonic() + 5.0
            beep("key", False)
            while time.monotonic() < t_end:
                rows = parse(sh.cmd(f"scan {f - 200_000} {f + 200_000} 80 3", timeout=30.0))
                if rows:
                    hold = rows if hold is None else [(a, max(b, d)) for (a, b), (_, d) in zip(hold, rows)]
            beep("release", False)
            time.sleep(2.0)
            if not hold:
                print("   no scan data")
                return 1
            pk_f, pk_l = max(hold, key=lambda x: x[1])
            med = statistics.median(l for _, l in hold)
            print(f"   strongest: {pk_f / 1e6:.4f} MHz at {pk_l:.1f} dBm ({pk_l - med:.1f} dB above the {med:.1f} dBm median);"
                  f" referred to the antenna terminals: {pk_l + args.pad:.1f} dBm")
            if pk_l - med < 15:
                print("   No carrier found (less than 15 dB above the floor). Check: radio keyed at the right frequency,"
                      " antenna on the HIGH port, pad in the chain, distance.")
                return 1
            if pk_l > -10:
                print("   WARNING: level above -10 dBm at the analyzer; add more pad or move the radio farther away.")
            fc = int(round(pk_f))

            print("\n== B. zero-span capture at the carrier, several RBWs (att 0 dB)")
            print("   rbw_kHz  floor_dBm  keyed_s  median   mean    sd    min     max   (steady interior)")
            for rbw in (10, 30, 100):
                sh.cmd(f"rbw {rbw}")
                fm, _ = floor_level(sh, fc)
                vals, rate = keyed_capture(sh, fc, f"rbw {rbw} kHz", False)
                a = analyse(vals, fm, rate)
                if a is None:
                    print(f"   {rbw:>6}  {fm:8.1f}   no keyed interval found")
                    continue
                print(f"   {rbw:>6}  {fm:8.1f}  {a['keyed_s']:6.2f}  {a['median']:7.2f} {a['mean']:7.2f} {a['sd']:5.2f} "
                      f"{a['min']:7.2f} {a['max']:7.2f}   n={a['n']}")

            print("\n== C. internal attenuator: level should stay put, floor should rise (rbw 30 kHz)")
            sh.cmd("rbw 30")
            print("   att_dB  floor_dBm  keyed_s  median   sd")
            for att in (0, 10, 20):
                sh.cmd(f"attenuate {att}")
                fm, _ = floor_level(sh, fc)
                vals, rate = keyed_capture(sh, fc, f"attenuation {att} dB", False)
                a = analyse(vals, fm, rate)
                if a is None:
                    print(f"   {att:>6}  {fm:8.1f}   no keyed interval found")
                    continue
                print(f"   {att:>6}  {fm:8.1f}  {a['keyed_s']:6.2f}  {a['median']:7.2f}  {a['sd']:5.2f}")
        finally:
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            restore_rbw(sh, base_rbw)
            restore_att(sh, base_att)
            sh.cmd("resume")
            print("\nrestored:", sh.cmd("sweep"), "RBW", sh.cmd("rbw")[-1], "att", read_att(sh),
                  "(input left on HIGH)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
