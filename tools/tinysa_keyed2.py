"""Follow-up to tinysa_keyed.py: explain the three oddities and measure the start-up/timing offset.

Usage:  python tools/tinysa_keyed2.py COM3 --pad 40 [--freq 462574800]

Sequence (HIGH input; you key only at a HIGH beep and release at the LOW beep):
  1. Floor check, radio NOT keyed (about 15 s of silence): floor vs internal attenuation 0/10/20 dB and RBW.
  2. ONE keying (~10 s): fine scans around the carrier at RBW 30, 10 and 3 kHz to see the filter shape.
  3. THREE timing captures: the capture starts first, a HIGH beep plays 2.0 s in, you key, and the script
     reports when the carrier appears relative to the beep and relative to the start of the capture.
Total: 4 key/release pairs. --pad is required (at least 20 dB). Restores sweep range, RBW and attenuation.
"""
import argparse
import os
import statistics
import sys
import threading
import time

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_keyed import beep, floor_level, parse  # noqa: E402
from tinysa_timing import (Shell, detect_att_mode, detect_rbw_mode, read_att,  # noqa: E402
                           restore_att, restore_rbw)

try:
    import winsound
except ImportError:
    winsound = None


def fine_scan(sh, fc, span, points, rbw, seconds):
    """Max-hold scans for `seconds` while keyed; returns list of (freq, dBm)."""
    sh.cmd(f"rbw {rbw}")
    hold = None
    t_end = time.monotonic() + seconds
    n = 0
    while time.monotonic() < t_end:
        rows = parse(sh.cmd(f"scan {fc - span} {fc + span} {points} 3", timeout=60.0))
        if rows:
            hold = rows if hold is None else [(a, max(b, d)) for (a, b), (_, d) in zip(hold, rows)]
            n += 1
    return hold, n


def shape(hold):
    pk_f, pk_l = max(hold, key=lambda x: x[1])
    out = []
    for off in (-30_000, -20_000, -10_000, -5_000, 0, 5_000, 10_000, 20_000, 30_000):
        f, l = min(hold, key=lambda x: abs(x[0] - (pk_f + off)))
        out.append(f"{off // 1000:+d}k:{l - pk_l:+.1f}")
    return pk_f, pk_l, "  ".join(out)


def timing_capture(sh, f, floor_mean, n=160_000, beep_at=2.0):
    box = {}

    def beeper():
        while time.perf_counter() < box["t_start"] + beep_at:
            time.sleep(0.001)
        box["t_beep"] = time.perf_counter()
        beep("key", False)

    box["t_start"] = time.perf_counter()
    th = threading.Thread(target=beeper, daemon=True)
    th.start()
    vals, times, total = sh.scanraw(f, n, 1, timeout=90.0)
    th.join()
    beep("release", False)
    time.sleep(2.5)
    rate = (len(times) - 1) / (times[-1] - times[0])
    t_beep = box["t_beep"] - box["t_start"]
    win = 50
    cs = [0.0]
    for v in vals:
        cs.append(cs[-1] + v)
    sm = [(cs[i + win] - cs[i]) / win for i in range(len(vals) - win)]
    top = statistics.median(sm[-int(0.5 * rate):]) if len(sm) > rate else max(sm)
    thr = (floor_mean + top) / 2
    idx = next((i for i, v in enumerate(sm) if v > thr), None)
    if idx is None or top < floor_mean + 12:
        return None
    return {"rate": rate, "total": total, "t_beep": t_beep, "level": top,
            "onset_arrival": times[idx], "onset_index": idx / rate}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("port")
    ap.add_argument("--pad", type=float, required=True)
    ap.add_argument("--freq", type=int, default=462_574_800)
    args = ap.parse_args()
    if args.pad < 20:
        print("Refusing to run: use at least 20 dB of pad between a transmitter's antenna and the tinySA input.")
        return 2
    fc = args.freq
    with serial.Serial(args.port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = detect_rbw_mode(sh)
        base_att = detect_att_mode(sh)
        print(f"snapshot: sweep {start} {stop} {pts}, rbw {'auto' if base_rbw is None else f'{base_rbw:g} kHz'}, "
              f"att {'auto' if base_att is None else f'{base_att:g} dB'}")
        try:
            sh.cmd("mode high input")
            sh.cmd("attenuate 0")
            print("\n== 1. floor with the radio NOT keyed (each value is the mean of 6000 points, measured twice)")
            print("   rbw_kHz  att_dB   floor_dBm (1st, 2nd)")
            for rbw in (30, 10):
                sh.cmd(f"rbw {rbw}")
                for att in (0, 10, 20, 0):
                    sh.cmd(f"attenuate {att}")
                    a, _ = floor_level(sh, fc)
                    b, _ = floor_level(sh, fc)
                    print(f"   {rbw:>6}  {att:>6}   {a:7.1f}  {b:7.1f}")
            sh.cmd("attenuate 0")
            sh.cmd("rbw 30")
            floor30, _ = floor_level(sh, fc)

            print("\n== 2. fine scans around the carrier (key at the HIGH beep, hold about 10 s)")
            time.sleep(3.0)
            beep("key", False)
            res = {}
            t_end = time.monotonic() + 10.0
            for rbw in (30, 10, 3):
                hold, n = fine_scan(sh, fc, 60_000, 61, rbw, max(1.5, (t_end - time.monotonic()) / (3 - [30, 10, 3].index(rbw))))
                res[rbw] = (hold, n)
            beep("release", False)
            time.sleep(2.0)
            for rbw, (hold, n) in res.items():
                if not hold:
                    print(f"   rbw {rbw:>2} kHz: no data")
                    continue
                pk_f, pk_l, sh_txt = shape(hold)
                print(f"   rbw {rbw:>2} kHz ({n} scans): peak {pk_f / 1e6:.4f} MHz at {pk_l:.1f} dBm; dB vs peak: {sh_txt}")
            if res.get(30) and res[30][0]:
                fc = int(round(max(res[30][0], key=lambda x: x[1])[0]))
                print(f"   carrier centre for the timing captures: {fc / 1e6:.4f} MHz")

            print("\n== 3. timing: the recording starts, the HIGH beep comes 2.0 s in (key then), LOW beep when done")
            sh.cmd("rbw 30")
            rows = []
            for k in range(3):
                r = timing_capture(sh, fc, floor30)
                if r is None:
                    print(f"   capture {k + 1}: no carrier edge found")
                    continue
                rows.append(r)
                print(f"   capture {k + 1}: {r['rate']:.0f} samples/s, beep at {r['t_beep']:.3f} s, carrier up at "
                      f"{r['onset_arrival']:.3f} s (arrival) / {r['onset_index']:.3f} s (sample index), "
                      f"delay after beep {r['onset_arrival'] - r['t_beep']:+.3f} s, level {r['level']:.1f} dBm")
            if rows:
                d = [r["onset_arrival"] - r["t_beep"] for r in rows]
                print(f"   delay after beep: mean {statistics.fmean(d):.3f} s, spread {max(d) - min(d):.3f} s "
                      f"(includes your reaction time, the radio's key-up time and the speaker latency)")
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
