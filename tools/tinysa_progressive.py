"""tinySA: do points of one long scanraw arrive progressively (usable for live feedback)?

Usage:  python tools/tinysa_progressive.py COM3 [freq_hz]
Restores the original sweep range, RBW (auto) and resume afterwards. Never saves configuration.
"""
import os
import sys

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import Shell, rbw_khz  # noqa: E402


def main():
    port = sys.argv[1]
    f = int(sys.argv[2]) if len(sys.argv) > 2 else 433_900_000
    n = 30000
    with serial.Serial(port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = rbw_khz(sh.cmd("rbw"))
        try:
            sh.cmd("rbw 30")
            for option in (0, 1):
                _, times, total = sh.scanraw(f, n, option, timeout=120.0)
                marks = [0, 1000, 5000, 10000, 20000, n - 1]
                print(f"option {option}: total {total:.3f} s; arrival time of point index:")
                print("   " + "   ".join(f"{i}: {times[i]:.3f}s" for i in marks))
        finally:
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            sh.cmd(f"rbw {base_rbw:g}")
            sh.cmd("resume")
            print("restored:", sh.cmd("sweep"), sh.cmd("status"))


if __name__ == "__main__":
    main()
