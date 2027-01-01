"""tinySA follow-up: how scanraw time scales with point count, and whether continuous mode streams.

Usage:  python tools/tinysa_scaling.py COM3 [freq_hz]
Restores the original sweep range, RBW (auto) and resume afterwards. Never saves configuration.
"""
import sys
import time

import serial

sys.path.insert(0, __import__("os").path.dirname(__file__))
from tinysa_timing import PROMPT, Shell, rbw_khz  # noqa: E402


def stream(sh, f, points, option, seconds):
    """Run a continuous scanraw for ~seconds; return list of (frame_end_time_s, n_points)."""
    ser = sh.ser
    ser.reset_input_buffer()
    t0 = time.perf_counter()
    ser.write(f"scanraw {f} {f} {points} {option}\r".encode("ascii"))
    # Collect raw bytes with arrival times for `seconds`, then send a byte to stop and drain.
    chunks = []                                   # (time_s, bytes)
    while time.perf_counter() - t0 < seconds:
        c = ser.read(ser.in_waiting or 1)
        if c:
            chunks.append((time.perf_counter() - t0, c))
    ser.write(b"\r")                              # any input from the PC stops continuous mode
    tail = sh._read_until(PROMPT, 5.0)
    stopped = tail.endswith(PROMPT)
    data = b"".join(c for _, c in chunks)
    print(f"   raw bytes in {seconds:.0f} s: {len(data)}   (one frame = {points * 3 + 2} bytes)")
    # Parse frames by structure: '{' then points * ('x', lo, hi) then '}'.
    frames, i = [], data.find(b"{")
    frame_bytes = points * 3 + 2
    offsets = []
    while 0 <= i and i + frame_bytes <= len(data):
        body = data[i + 1:i + 1 + points * 3]
        if all(body[k * 3:k * 3 + 1] == b"x" for k in range(points)) and data[i + frame_bytes - 1:i + frame_bytes] == b"}":
            offsets.append(i + frame_bytes)
            i = data.find(b"{", i + frame_bytes)
        else:
            break
    # Approximate each frame's completion time from the chunk arrival times.
    cum = 0
    times = []
    for off in offsets:
        while cum < len(chunks) and sum(len(c) for _, c in chunks[:cum + 1]) < off:
            cum += 1
        times.append(chunks[min(cum, len(chunks) - 1)][0])
    frames = [(t, points) for t in times]
    return frames, stopped


def main():
    port = sys.argv[1]
    f = int(sys.argv[2]) if len(sys.argv) > 2 else 433_900_000
    with serial.Serial(port, 115200, timeout=0.1) as ser:
        sh = Shell(ser)
        sh.wake()
        start, stop, pts = sh.cmd("sweep")[0].split()
        base_rbw = rbw_khz(sh.cmd("rbw"))
        try:
            sh.cmd("rbw 30")
            if "--skip-scaling" not in sys.argv:
                print("== scanraw time vs point count (rbw 30 kHz, buffered)")
                print("   points  total_s   ms/point")
                for n in (10, 20, 50, 100, 290, 600, 1000):
                    vals, times, total = sh.scanraw(f, n, 0, timeout=30.0)
                    print(f"   {n:6d}  {total:7.3f}   {1000 * total / n:7.3f}")

            print("\n== continuous mode (option 3 = unbuffered + continuous), 3 s, 290 points")
            frames, stopped = stream(sh, f, 290, 3, 3.0)
            print(f"   frames received: {len(frames)}, stopped cleanly (prompt back): {stopped}")
            if len(frames) >= 2:
                gaps = [b[0] - a[0] for a, b in zip(frames, frames[1:])]
                print(f"   frame interval: mean {sum(gaps) / len(gaps) * 1000:.1f} ms, "
                      f"min {min(gaps) * 1000:.1f}, max {max(gaps) * 1000:.1f}")
                total_pts = sum(n for _, n in frames)
                print(f"   sustained rate: {total_pts / (frames[-1][0] - frames[0][0] + gaps[0]):.0f} points/s")
        finally:
            print("\n== restoring")
            sh.wake()
            sh.cmd(f"sweep {start} {stop} {pts}")
            sh.cmd(f"rbw {base_rbw:g}")
            sh.cmd("resume")
            print("   now:", sh.cmd("sweep"), sh.cmd("status"))


if __name__ == "__main__":
    main()
