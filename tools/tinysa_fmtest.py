"""tinySA on a real signal: FM broadcast band (88-108 MHz) on the LOW input.

Usage:  python tools/tinysa_fmtest.py COM3 [pad_db]
Sets `mode low input` (FM broadcast is below 240 MHz, so the high input cannot see it), surveys
88-108 MHz, then measures the strongest station: level stability, and scanraw vs `data 2` on a real
signal. pad_db is the external pad in front of the input (default 0); it is only used to print the
level referred to the antenna.

Restores the original sweep range and RBW exactly, and resumes sweeping. Does NOT touch attenuation
(auto vs fixed cannot be read back over serial) and never saves configuration. The input mode is
left on LOW, which is what this test needs.
"""
import os
import statistics
import sys
import time

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import Shell, describe, detect_rbw_mode, restore_rbw  # noqa: E402


def local_peaks(rows):
    pts = []
    for r in rows:
        p = r.split()
        if len(p) >= 2:
            try:
                pts.append((float(p[0]), float(p[1])))
            except ValueError:
                pass
    peaks = [pts[i] for i in range(1, len(pts) - 1)
             if pts[i][1] >= pts[i - 1][1] and pts[i][1] > pts[i + 1][1]]
    return pts, sorted(peaks, key=lambda x: -x[1])


def main():
    port = sys.argv[1]
    pad = float(sys.argv[2]) if len(sys.argv) > 2 else 0.0
    with serial.Serial(port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = detect_rbw_mode(sh)
        print(f"snapshot: sweep {start} {stop} {pts}, rbw "
              f"{'auto' if base_rbw is None else f'{base_rbw:g} kHz'}")
        try:
            print("mode low input ->", sh.cmd("mode low input"))
            sh.cmd("rbw 30")

            print("\n== survey 88-108 MHz (200 points, rbw 30 kHz)")
            t0 = time.perf_counter()
            rows = sh.cmd("scan 88000000 108000000 200 3", timeout=180.0)
            print(f"   took {time.perf_counter() - t0:.1f} s, {len(rows)} rows")
            allpts, peaks = local_peaks(rows)
            if not allpts:
                print("   no data returned")
                return 1
            floor = statistics.median(l for _, l in allpts)
            print(f"   median level (floor) {floor:.1f} dBm")
            for fr, lvl in peaks[:8]:
                print(f"   peak {fr / 1e6:8.3f} MHz  {lvl:7.1f} dBm at the analyzer"
                      f"  ({lvl + pad:7.1f} dBm at the antenna, if the pad is {pad:g} dB)")
            f = int(peaks[0][0])
            print(f"   using {f / 1e6:.3f} MHz")

            print("\n== stability at the strongest station (scanraw, 5000 points, rbw 30 kHz)")
            means = []
            for i in range(5):
                vals, _, total = sh.scanraw(f, 5000, 1, timeout=60.0)
                means.append(statistics.fmean(vals))
                print(f"   run {i + 1}: {describe(vals)}")
            print(f"   run-to-run spread of the mean: sd {statistics.pstdev(means):.2f} dB, "
                  f"range {max(means) - min(means):.2f} dB")

            print("\n== scanraw vs `data 2` on the real signal")
            vals, _, _ = sh.scanraw(f, 2000, 1)
            sh.cmd(f"sweep {f} {f} 290")
            sh.cmd("resume")
            time.sleep(2.0)
            data = []
            for x in sh.cmd("data 2"):
                try:
                    data.append(float(x))
                except ValueError:
                    pass
            print("   scanraw:", describe(vals))
            if data:
                print("   data 2 :", describe(data))
                print(f"   mean difference (scanraw - data): {statistics.fmean(vals) - statistics.fmean(data):+.2f} dB")

            print("\n== RBW effect (FM broadcast is WIDEBAND, +/-75 kHz, so its level rises with RBW and"
                  "\n   fluctuates at narrow RBW; only a narrowband carrier stays flat)")
            for r in ("10", "30", "100"):
                sh.cmd(f"rbw {r}")
                vals, _, _ = sh.scanraw(f, 3000, 1)
                print(f"   rbw {r:>3} kHz: mean {statistics.fmean(vals):7.2f} dBm  sd {statistics.pstdev(vals):5.2f}")
        finally:
            print("\n== restoring sweep and RBW")
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            restore_rbw(sh, base_rbw)
            sh.cmd("resume")
            print("   now:", sh.cmd("sweep"), sh.cmd("rbw")[-1], sh.cmd("status"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
