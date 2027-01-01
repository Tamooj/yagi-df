"""Read-only: dump the tinySA's current sweep settings and trace over serial and summarize the peaks.

Usage:  python tools/tinysa_trace.py COM3
Sends only `sweep`, `rbw`, `status`, `attenuate`, `frequencies` and `data 2` (no settings are changed),
so it is safe to run while you are using the unit by hand. Compare the peaks with the screen.
"""
import os
import statistics
import sys

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import Shell  # noqa: E402


def floats(lines):
    out = []
    for x in lines:
        try:
            out.append(float(x))
        except ValueError:
            pass
    return out


def main():
    with serial.Serial(sys.argv[1], 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        print("sweep    :", sh.cmd("sweep"))
        print("rbw      :", sh.cmd("rbw"))
        print("attenuate:", sh.cmd("attenuate"))
        print("status   :", sh.cmd("status"))
        freqs = floats(sh.cmd("frequencies"))
        data = floats(sh.cmd("data 2"))
        print(f"frequencies: {len(freqs)} values, data 2: {len(data)} values")
        if not freqs or len(freqs) != len(data):
            return 1
        floor = statistics.median(data)
        print(f"median {floor:.1f} dBm, max {max(data):.1f} dBm, min {min(data):.1f} dBm")
        peaks = sorted(((data[i], freqs[i]) for i in range(1, len(data) - 1)
                        if data[i] >= data[i - 1] and data[i] > data[i + 1]), reverse=True)
        for lvl, f in peaks[:10]:
            print(f"   {f / 1e6:9.3f} MHz  {lvl:7.1f} dBm")
        near = min(range(len(freqs)), key=lambda i: abs(freqs[i] - 99_325_000))
        print(f"nearest point to 99.325 MHz: {freqs[near] / 1e6:.3f} MHz = {data[near]:.1f} dBm "
              f"(screen marker said -56.0 dBm)")

        if "--scan" in sys.argv:
            # Same range/points as the unit is already using; pauses the sweep briefly, then resumes.
            start, stop, pts = sh.cmd("sweep")[0].split()
            print(f"\n`scan {start} {stop} {pts} 3` over the same range:")
            rows = sh.cmd(f"scan {start} {stop} {pts} 3", timeout=120.0)
            sh.cmd("resume")
            sc = []
            for r in rows:
                p = r.split()
                try:
                    sc.append((float(p[0]), float(p[1])))
                except (ValueError, IndexError):
                    pass
            print(f"   {len(sc)} rows; first rows: {rows[:3]}")
            if sc:
                lv = [l for _, l in sc]
                print(f"   median {statistics.median(lv):.1f} dBm, max {max(lv):.1f} dBm, min {min(lv):.1f} dBm")
                top = sorted(((l, f) for f, l in sc), reverse=True)[:5]
                for l, f in top:
                    print(f"   {f / 1e6:9.3f} MHz  {l:7.1f} dBm")
            print("   status after:", sh.cmd("status"), " sweep:", sh.cmd("sweep"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
