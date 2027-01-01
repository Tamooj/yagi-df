"""tinySA: can one long scanraw capture cover a whole antenna swing? Measures sample period vs RBW.

Usage:  python tools/tinysa_longscan.py COM3 [freq_hz]
For each RBW, times scanraw at N = 1000 and N = 30000 points and solves total = overhead + N * period.
Restores the original sweep range, RBW (auto) and resume afterwards. Never saves configuration.
"""
import os
import statistics
import sys

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import Shell, rbw_khz  # noqa: E402


def main():
    port = sys.argv[1]
    f = int(sys.argv[2]) if len(sys.argv) > 2 else 433_900_000
    with serial.Serial(port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = rbw_khz(sh.cmd("rbw"))
        try:
            print("rbw_kHz   t(1000)  t(30000)   overhead_s  period_us   rate_pts/s   dBm sd   distinct")
            for rbw in ("3", "10", "30", "100", "300"):
                sh.cmd(f"rbw {rbw}")
                _, _, t1 = sh.scanraw(f, 1000, 0, timeout=60.0)
                vals, _, t2 = sh.scanraw(f, 30000, 0, timeout=120.0)
                period = (t2 - t1) / 29000.0
                overhead = t1 - 1000 * period
                print(f"{rbw:>7}  {t1:8.3f}  {t2:8.3f}   {overhead:9.3f}  {period * 1e6:9.1f}   "
                      f"{1 / period:9.0f}   {statistics.pstdev(vals):6.2f}   {len(set(vals)):5d}")
        finally:
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            sh.cmd(f"rbw {base_rbw:g}")
            sh.cmd("resume")
            print("restored:", sh.cmd("sweep"), sh.cmd("status"))


if __name__ == "__main__":
    main()
