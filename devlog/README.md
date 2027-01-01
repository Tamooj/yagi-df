# devlog: development telemetry from the phone to the desktop

**Temporary development tool.** While the Android app is being built, it streams its readings (compass, signal
level, sweeps) and log lines over the local network to a listener on the PC, so Claude Code can read them as they
arrive. Remove it from release builds. It is unauthenticated plain TCP and sends raw sensor data. It lives in this
repository as a self-contained folder and can be moved to its own repository later.

```
phone app --(TCP, one JSON object per line)--> devlog_listener.py --> devlogs/*.jsonl  <-- Claude Code reads
```

## Pieces
| Path | What |
|---|---|
| `listener/devlog_listener.py` | Desktop listener. Python standard library only. |
| `listener/test_devlog_listener.py` | Tests for the listener (`python -m unittest`). |
| `src/main/kotlin/devlog/DevLogClient.kt` | Phone side. Pure `java.net`, never blocks the caller, bounded queue (oldest dropped), reconnects. |
| `src/main/kotlin/devlog/DevLogDemo.kt` | Sends a synthetic swing, to prove the link end to end. |
| `src/test/kotlin/devlog/` | Client tests (in-process server). |

## Use
1. On the PC: `python devlog/listener/devlog_listener.py` (defaults to port 9777, output in `devlogs/`, ignored by git).
   Windows may ask to allow Python through the firewall: allow it on **Private** networks only.
2. In the app: `val log = DevLogClient("<PC LAN IP>", 9777, "phone")`, then `log.event("sample", mapOf("heading" to h, "dbm" to level))`
   and `log.log("info", "text")`. Needs the `INTERNET` permission on Android.
3. Claude Code reads `devlogs/latest.jsonl` (the newest connection) or the per-connection file.

Message shape: `{"t": <phone epoch ms>, "type": "...", ...fields}`; the listener adds `rx` (PC receive time) and `peer`,
so clock offset is about `rx - t` (including network delay). The client sends a `hello` first.

Limits: plain TCP with no acknowledgements, so the one message written at the instant a link drops can be lost;
everything queued afterwards is delivered when the client reconnects. The queue holds 5000 messages, then drops the oldest.

## Building and installing the app without the cable
```
gradlew :app:assembleDebug
adb tcpip 5555                    # once, with the USB cable plugged in; lasts until the phone reboots
adb connect <phone IP>:5555       # then unplug; the tinySA can have the cable
adb -s <phone IP>:5555 push app\build\outputs\apk\debug\app-debug.apk /data/local/tmp/app.apk
adb -s <phone IP>:5555 shell pm install -r /data/local/tmp/app.apk
adb -s <phone IP>:5555 shell rm /data/local/tmp/app.apk
```
Use push plus `pm install`, not plain `adb install`: on this Samsung the streamed install dropped the connection.
The phone's IP can change (DHCP); reserve one in the router. On Samsung, keep Auto Blocker off for installs.

## Try it on the PC alone
```
python devlog/listener/devlog_listener.py --host 127.0.0.1
gradlew :devlog:devLogDemo            # second terminal; add -PdevHost=<ip> to target another machine
```

## Tests
```
gradlew :devlog:test
python -m unittest devlog/listener/test_devlog_listener.py -v
```

## Removing it
Drop `implementation(project(":devlog"))` from the app module (or put it in the debug build type only) and stop
the listener. Nothing in `core` depends on it.
