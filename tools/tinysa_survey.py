"""tinySA quick survey: max-hold over several scans, top peaks and a coarse text plot.

Usage:  python tools/tinysa_survey.py COM3 START_HZ STOP_HZ [points] [rbw_khz] [repeats] [low|high]
Example (FM band on the low input, wide RBW so 200 kHz stations stand out):
        python tools/tinysa_survey.py COM3 86000000 110000000 240 100 3 low

Restores the original sweep range and RBW exactly and resumes sweeping. Leaves attenuation alone.
If an input (low|high) is given it sets `mode <input> input` and leaves it set.
"""
import os
import statistics
import sys
import time

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import Shell, detect_rbw_mode, restore_rbw  # noqa: E402


def parse(rows):
    out = []
    for r in rows:
        p = r.split()
        if len(p) >= 2:
            try:
                out.append((float(p[0]), float(p[1])))
            except ValueError:
                pass
    return out


def main():
    port = sys.argv[1]
    f0, f1 = int(sys.argv[2]), int(sys.argv[3])
    points = int(sys.argv[4]) if len(sys.argv) > 4 else 240
    rbw = sys.argv[5] if len(sys.argv) > 5 else "100"
    repeats = int(sys.argv[6]) if len(sys.argv) > 6 else 3
    inp = sys.argv[7] if len(sys.argv) > 7 else None
    with serial.Serial(port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = detect_rbw_mode(sh)
        try:
            if inp:
                sh.cmd(f"mode {inp} input")
            sh.cmd(f"rbw {rbw}")
            maxhold = None
            for i in range(repeats):
                t0 = time.perf_counter()
                pts_i = parse(sh.cmd(f"scan {f0} {f1} {points} 3", timeout=180.0))
                print(f"scan {i + 1}: {len(pts_i)} points in {time.perf_counter() - t0:.2f} s")
                maxhold = pts_i if maxhold is None else [
                    (f, max(a, b)) for (f, a), (_, b) in zip(maxhold, pts_i)]
            levels = [l for _, l in maxhold]
            floor = statistics.median(levels)
            print(f"\nmax-hold of {repeats} scans, rbw {rbw} kHz: median {floor:.1f} dBm, "
                  f"max {max(levels):.1f} dBm, spread above median {max(levels) - floor:.1f} dB")
            peaks = sorted((p for i, p in enumerate(maxhold[1:-1], 1)
                            if p[1] >= maxhold[i - 1][1] and p[1] > maxhold[i + 1][1]),
                           key=lambda x: -x[1])
            for f, l in peaks[:12]:
                print(f"   {f / 1e6:9.3f} MHz  {l:7.1f} dBm  ({l - floor:+5.1f} dB vs median)")
            # coarse text plot: 60 columns, height 8 rows
            cols = 60
            chunk = max(1, len(levels) // cols)
            col_max = [max(levels[i:i + chunk]) for i in range(0, len(levels), chunk)][:cols]
            lo, hi = min(levels), max(levels)
            print(f"\n   {hi:7.1f} dBm top ... {lo:7.1f} dBm bottom; {f0 / 1e6:.1f} to {f1 / 1e6:.1f} MHz")
            for row in range(8, 0, -1):
                thr = lo + (hi - lo) * (row - 1) / 8
                print("   |" + "".join("#" if v >= thr else " " for v in col_max))
        finally:
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            restore_rbw(sh, base_rbw)
            sh.cmd("resume")
            print("\nrestored:", sh.cmd("sweep"), sh.cmd("rbw")[-1], sh.cmd("status"))


if __name__ == "__main__":
    main()
