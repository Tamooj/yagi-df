"""Canned path check: can the tinySA see known signals (FM broadcast, NOAA Weather Radio)?

Usage:  python tools/tinysa_pathcheck.py COM3
Low input only. Sets `mode low input`, scans each candle band a few times (max-hold), takes the median as
the noise floor and passes a candle when its strongest peak is at least `min_db` above that floor.
It proves the signal path is alive (port, antenna, connectors, frequency window); it does NOT prove level
accuracy. Restores the original sweep range and RBW (auto vs manual is detected) and resumes sweeping.
"""
import os
import statistics
import sys

import serial

sys.path.insert(0, os.path.dirname(__file__))
from tinysa_timing import (Shell, detect_att_mode, detect_rbw_mode, read_att,  # noqa: E402
                           restore_att, restore_rbw)

# name, start_hz, stop_hz, points, rbw_khz, min_db_above_floor
CANDLES = [
    ("FM broadcast", 87_500_000, 108_000_000, 240, 100, 15.0),
    ("NOAA Weather Radio", 162_300_000, 162_650_000, 140, 10, 6.0),
]
REPEATS = 3


def parse(rows):
    out = []
    for r in rows:
        p = r.split()
        try:
            out.append((float(p[0]), float(p[1])))
        except (ValueError, IndexError):
            pass
    return out


def check(sh, name, f0, f1, points, rbw, min_db):
    sh.cmd(f"rbw {rbw}")
    hold = None
    for _ in range(REPEATS):
        pts = parse(sh.cmd(f"scan {f0} {f1} {points} 3", timeout=120.0))
        hold = pts if hold is None else [(f, max(a, b)) for (f, a), (_, b) in zip(hold, pts)]
    if not hold:
        return False, f"{name}: no data returned"
    levels = [l for _, l in hold]
    floor = statistics.median(levels)
    peaks = sorted(((l, f) for f, l in hold), reverse=True)
    best_l, best_f = peaks[0]
    margin = best_l - floor
    ok = margin >= min_db
    verdict = "PASS" if ok else "FAIL"
    line = (f"{verdict}  {name:<20} strongest {best_f / 1e6:9.3f} MHz at {best_l:6.1f} dBm, "
            f"{margin:5.1f} dB above the {floor:6.1f} dBm floor (needs {min_db:g} dB, RBW {rbw} kHz)")
    return ok, line


def main():
    with serial.Serial(sys.argv[1], 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = detect_rbw_mode(sh)
        att_found = read_att(sh)
        base_att = detect_att_mode(sh)
        results = []
        try:
            sh.cmd("mode low input")
            # The candles are weak (-60 to -90 dBm): use 0 dB attenuation or the floor rises by the attenuator
            # value (a stray 30 dB on auto made the check fail from a "bad" starting state).
            sh.cmd("attenuate 0")
            for c in CANDLES:
                results.append(check(sh, *c))
        finally:
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            restore_rbw(sh, base_rbw)
            restore_att(sh, base_att)
            sh.cmd("resume")
        print("Path check, LOW input")
        print(f"  (started with attenuation {att_found:g} dB, "
              f"{'auto' if base_att is None else 'manual'}; forced to 0 dB for the check, then put back)")
        for _, line in results:
            print("  " + line)
        passed = [ok for ok, _ in results]
        if all(passed):
            print("=> Path looks alive: the analyzer sees the known signals.")
        elif any(passed):
            print("=> Partly alive. A weak candle failing alone usually just means no strong local transmitter"
                  " (normal for NOAA); FM is the better indicator.")
        else:
            print("=> Nothing above the noise. Check the antenna connection, that it is on the LOW input,"
                  " and that the band is right for your region.")
        print("   restored:", sh.cmd("sweep"), "RBW", sh.cmd("rbw")[-1], "att", read_att(sh), sh.cmd("status"))
        return 0 if any(passed) else 1


if __name__ == "__main__":
    sys.exit(main())
