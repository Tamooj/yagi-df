"""tinySA (basic) bench test: scanraw rate, buffering, repeated-value runs, scaling vs `data`.

Usage:  python tools/tinysa_timing.py COM3 [freq_hz]

Changes sweep/RBW settings while running and restores the sweep range afterwards (RBW goes back to
auto). Never calls saveconfig, so nothing is written to the device's stored configuration.
Does not change the input port: set low/high input on the device itself first.
"""
import statistics
import sys
import time

import serial  # pyserial

PROMPT = b"ch> "


class Shell:
    def __init__(self, ser):
        self.ser = ser

    def _read_until(self, end_bytes, timeout):
        buf = b""
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            chunk = self.ser.read(self.ser.in_waiting or 1)
            if chunk:
                buf += chunk
                if buf.endswith(end_bytes):
                    return buf
        return buf

    def wake(self):
        self.ser.write(b"\r")
        self._read_until(PROMPT, 2.0)

    def cmd(self, text, timeout=10.0):
        self.ser.reset_input_buffer()
        self.ser.write(text.encode("ascii") + b"\r")
        raw = self._read_until(PROMPT, timeout)
        lines = raw.decode("ascii", errors="replace").replace("\r\n", "\n").split("\n")
        return [l for l in lines[1:] if l.strip() and l.strip() != "ch>"]

    def read_exact(self, n, deadline):
        buf = b""
        while len(buf) < n and time.monotonic() < deadline:
            chunk = self.ser.read(n - len(buf))
            buf += chunk
        return buf

    def scanraw(self, f, points, option, timeout=30.0):
        """Return (dbm_list, arrival_times_s, total_s) or raise RuntimeError."""
        self.ser.reset_input_buffer()
        line = f"scanraw {f} {f} {points} {option}"
        t0 = time.perf_counter()
        self.ser.write(line.encode("ascii") + b"\r")
        deadline = time.monotonic() + timeout
        # skip echo until '{'
        while True:
            b = self.read_exact(1, deadline)
            if not b:
                raise RuntimeError("timeout waiting for '{'")
            if b == b"{":
                break
        vals, times = [], []
        for _ in range(points):
            hdr = self.read_exact(1, deadline)
            if hdr != b"x":
                raise RuntimeError(f"expected 'x', got {hdr!r} at point {len(vals)}")
            data = self.read_exact(2, deadline)
            if len(data) != 2:
                raise RuntimeError("short read")
            times.append(time.perf_counter() - t0)
            vals.append((data[0] | (data[1] << 8)) / 32.0 - 128.0)
        end = self.read_exact(1, deadline)
        if end != b"}":
            raise RuntimeError(f"expected '}}', got {end!r}")
        total = time.perf_counter() - t0
        self._read_until(PROMPT, 3.0)
        return vals, times, total


def rbw_khz(reply_lines):
    """Parse the reply of a bare `rbw` command (last line looks like '32kHz') into a number of kHz."""
    return float(reply_lines[-1].lower().replace("khz", "").strip())


def detect_rbw_mode(sh):
    """Snapshot the RBW setting faithfully. Returns None if the unit was on `auto`, else the manual kHz.

    The serial reply only shows the current number, so `auto` and a manual value look the same. Test it:
    switch to auto and see whether the number stays put (then it was auto). Call this *before* changing
    the sweep range, because auto depends on the span. Leaves the unit exactly as it found it.
    """
    v0 = rbw_khz(sh.cmd("rbw"))
    sh.cmd("rbw auto")
    v1 = rbw_khz(sh.cmd("rbw"))
    if abs(v1 - v0) <= 1.0:
        return None
    sh.cmd(f"rbw {v0:g}")
    return v0


def restore_rbw(sh, mode):
    sh.cmd("rbw auto" if mode is None else f"rbw {mode:g}")


def read_att(sh):
    """Current attenuation in dB from a bare `attenuate` (reply: usage line, then the value)."""
    return float(sh.cmd("attenuate")[-1].strip())


def detect_att_mode(sh):
    """Snapshot attenuation faithfully, like detect_rbw_mode. Returns None if on `auto`, else manual dB.

    Caveat: a manual value that happens to equal what auto would pick right now is reported as auto.
    Call before changing the sweep range, since auto depends on the sweep.
    """
    v0 = read_att(sh)
    sh.cmd("attenuate auto")
    v1 = read_att(sh)
    if abs(v1 - v0) < 0.5:
        return None
    sh.cmd(f"attenuate {v0:g}")
    return v0


def restore_att(sh, mode):
    sh.cmd("attenuate auto" if mode is None else f"attenuate {mode:g}")


def longest_run(xs):
    best = cur = 1
    for a, b in zip(xs, xs[1:]):
        cur = cur + 1 if a == b else 1
        best = max(best, cur)
    return best


def describe(vals):
    return (f"mean {statistics.fmean(vals):7.2f} dBm  sd {statistics.pstdev(vals):5.2f}  "
            f"min {min(vals):7.2f} max {max(vals):7.2f}  distinct {len(set(vals)):3d}  "
            f"longest identical run {longest_run(vals)}")


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    port = sys.argv[1]
    want_f = int(sys.argv[2]) if len(sys.argv) > 2 else None

    with serial.Serial(port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()

        base_sweep = sh.cmd("sweep")
        base_rbw = sh.cmd("rbw")
        print("baseline sweep:", base_sweep)
        print("baseline rbw  :", base_rbw)
        start, stop, pts = base_sweep[0].split()

        try:
            # ---- 1. survey 240-960 MHz for a strong signal
            print("\n== survey 240-960 MHz (scan, 290 points)")
            t0 = time.perf_counter()
            rows = sh.cmd("scan 240000000 960000000 290 3", timeout=60.0)
            print(f"   took {time.perf_counter() - t0:.2f} s, {len(rows)} rows")
            peaks = []
            for r in rows:
                parts = r.split()
                if len(parts) >= 2:
                    try:
                        peaks.append((float(parts[1]), float(parts[0])))
                    except ValueError:
                        pass
            peaks.sort(reverse=True)
            for lvl, fr in peaks[:6]:
                print(f"   peak {fr / 1e6:9.3f} MHz  {lvl:7.1f} dBm")
            if peaks:
                floor = statistics.median(p[0] for p in peaks)
                print(f"   median level (floor) {floor:.1f} dBm")
            f = want_f or (int(peaks[0][1]) if peaks and peaks[0][0] > -85 else 433_900_000)
            print(f"   using {f / 1e6:.3f} MHz for the timing tests")

            # ---- 2. scanraw rate vs RBW, buffered vs unbuffered
            print("\n== scanraw zero-span rate (290 points)")
            print("   rbw_kHz option  total_s  pts/s   first_pt_ms  dBm stats")
            for rbw in ("3", "10", "30", "100", "300"):
                sh.cmd(f"rbw {rbw}")
                for option in (0, 1):
                    try:
                        vals, times, total = sh.scanraw(f, 290, option)
                    except RuntimeError as e:
                        print(f"   {rbw:>7} {option:>6}  ERROR {e}")
                        sh.wake()
                        continue
                    print(f"   {rbw:>7} {option:>6}  {total:6.3f}  {290 / total:6.0f}   "
                          f"{times[0] * 1000:9.1f}    {describe(vals)}")

            # ---- 3. scaling: scanraw vs data 2 at the same setting
            print("\n== scaling check: scanraw vs `data 2` (rbw 30 kHz)")
            sh.cmd("rbw 30")
            vals, _, _ = sh.scanraw(f, 290, 0)
            sh.cmd(f"sweep {f} {f} 290")
            sh.cmd("resume")
            time.sleep(1.5)
            data = [float(x) for x in sh.cmd("data 2") if x.replace('.', '', 1).replace('e', '', 1)
                    .replace('-', '').replace('+', '').isdigit() or 'e' in x]
            print("   scanraw:", describe(vals))
            if data:
                print("   data 2 :", describe(data))
                print(f"   mean difference (scanraw - data): {statistics.fmean(vals) - statistics.fmean(data):+.2f} dB")
        finally:
            print("\n== restoring sweep and RBW")
            sh.wake()
            print("  ", sh.cmd(f"sweep {start} {stop} {pts}"))
            print("  ", sh.cmd(f"rbw {rbw_khz(base_rbw):g}"))   # the original fixed value, not `auto`
            print("  ", sh.cmd("resume"))
            print("   now:", sh.cmd("sweep"), sh.cmd("status"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
