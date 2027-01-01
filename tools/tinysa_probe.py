"""Minimal tinySA serial probe.

Usage:  python tools/tinysa_probe.py COM3 version info help
Sends each argument as one command (CR-terminated), prints the reply, and stops at the 'ch> ' prompt.
Only send commands you understand: some (e.g. `clearconfig`, `reset`, `sweep`) change device state.
"""
import sys
import time

import serial  # pyserial

PROMPT = b"ch> "


def read_until_prompt(ser, timeout):
    buf = b""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        chunk = ser.read(ser.in_waiting or 1)
        if chunk:
            buf += chunk
            if buf.endswith(PROMPT):
                return buf, True
    return buf, False


def command(ser, text, timeout=5.0):
    ser.reset_input_buffer()
    ser.write(text.encode("ascii") + b"\r")
    raw, got_prompt = read_until_prompt(ser, timeout)
    return raw, got_prompt


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    port, cmds = sys.argv[1], sys.argv[2:]
    with serial.Serial(port, 115200, timeout=0.2) as ser:
        ser.write(b"\r")                      # wake the shell
        raw, ok = read_until_prompt(ser, 2.0)
        print(f"[wake] prompt seen: {ok}; {len(raw)} bytes")
        for c in cmds:
            t0 = time.monotonic()
            raw, ok = command(ser, c)
            dt = time.monotonic() - t0
            print(f"\n=== {c}   ({dt:.2f} s, prompt seen: {ok}, {len(raw)} bytes)")
            print(raw.decode("ascii", errors="replace").replace("\r\n", "\n").rstrip())
    return 0


if __name__ == "__main__":
    sys.exit(main())
