<h1 align="center">🎸 Line 6 Edit — 64-bit revival for modern macOS</h1>

<p align="center">
  <b>Edit your Flextone II (and other MIDI-connected Line 6 gear) on today's Macs again.</b><br>
  Intel or Apple Silicon · Java 8 – 21+ · no Rosetta, no VM, no Windows
</p>

<p align="center">
  <img src="docs/images/editor.png" width="640" alt="Line 6 Edit editor running on a 64-bit Java">
</p>

---

## The problem

Line 6 Edit 3.06 (2014) is the official editor/librarian for the **Flextone II/III, POD 2.0/Pro, PODxt family, HD147 and Vetta II**. On any Mac newer than macOS 10.14 it just refuses to start: *"This app is 32-bit"*.

It turns out the app is **almost entirely Java**. Only a few small pieces are 32-bit:

| Piece | What it does | Arch |
|---|---|---|
| `JavaApplicationStub` | launcher, forces `-d32` | i386 / PPC |
| `L6MIDIJava.jnilib` | all MIDI I/O, device detection | i386 / PPC |
| `L6PlatformUtils.jnilib` | folders, cursor, trash | i386 / PPC |
| `L6NativeBrowser.jnilib` | embedded web view (Windows path only) | i386 / PPC |

So instead of emulating anything, this project **replaces those native libraries with pure Java** and keeps Line 6's own Java code working.

<p align="center"><img src="docs/images/architecture.svg" width="820" alt="Before/after architecture"></p>

## How it works

1. **Bytecode patcher** ([`patcher/src/Patcher.java`](patcher/src/Patcher.java)) uses [ASM](https://asm.ow2.io/) to give each of the 51 `native` methods a short body. The body forwards the call to a static Java method with the same signature. It also makes `L6StaticUtils.LoadLibrary` report success and drops the old `.jnilib` files.
2. **Java replacement** ([`shim/src/l6shim/Natives.java`](shim/src/l6shim/Natives.java)) implements those methods on top of `javax.sound.midi`, which uses CoreMIDI on macOS:
   - lists MIDI in/out ports and opens/closes them
   - sends CC, PC and SysEx, including SysEx split across several calls, paced at MIDI wire speed for cheap USB-MIDI cables
   - receives MIDI, reassembles chunked SysEx and drops real-time noise
   - **device detection that matches the original:** it sends a Universal Device Inquiry and decodes Line 6 replies (`00 01 0C`) into product IDs and versions with the same rules as the native code. The rules came from disassembling the i386 library (details below).
3. **Apple MRJ stubs** ([`shim/src/com/apple/mrj`](shim/src/com/apple/mrj)) stand in for Apple's long-removed MRJ toolkit. The About, Preferences and Quit menu items are connected through `java.awt.Desktop` on Java 9+, or `com.apple.eawt` on Java 8.
4. A **bash launcher** finds any installed Java and starts the app. It logs all MIDI traffic to `~/Library/Logs/Line 6 Edit 64-bit.log`.

### Device-ID decoding (recovered from `L6MIDIDeviceIO::CheckNextSysexPacket`)

```
F0 7E cc 06 02 | 00 01 0C | fL fM | mL mM | v0 v1 v2 v3 | F7
                 Line 6     family  member  version

if fL == 0 and fM in (0x00, 0x40):  id = mM<<8 | mL          # POD 2.0 = 0x0300, Flextone II = 0x0200
else:                               id = fM<<24 | fL<<16 | mL # PODxt = 0x030002, Flextone III = 0x030003

version: if v1..v3 are ASCII digits → (v1-'0', v2-'0', v3-'0', letter v0)
         packed as a<<24 | b<<20 | c<<16 | lowercase-letter
```

## Screenshots

<p align="center">
  <img src="docs/images/device-detected.png" height="300" alt="Flextone II detected over MIDI">
  &nbsp;
  <img src="docs/images/tone-locker.png" height="300" alt="Tone locker with 36 presets loaded">
</p>

*Screenshots are from the test setup: the app running on 64-bit OpenJDK and connected to the [simulated Flextone II](test/fake-flextone/src/fake/FakeProvider.java), so preset names read "FAKE FLEXTONE".*

## Quick start (macOS)

You need:
- **Line 6 Edit 3.06 for Mac** (`Line 6 Edit 3.06.0.dmg`), downloaded free from [line6.com](https://line6.com/software/). This repo does **not** include any Line 6 code; the build script patches your own copy.
- **A JDK 8 or newer**, e.g. [Temurin](https://adoptium.net).
- **A USB-MIDI interface.** Connect interface OUT → amp MIDI IN and amp MIDI OUT → interface IN. Set the amp to MIDI channel 1 or Omni.

```bash
git clone https://github.com/<you>/line6-edit-64bit.git
cd line6-edit-64bit
./build-mac.sh ~/Downloads/"Line 6 Edit 3.06.0.dmg"
open dist/"Line 6 Edit (64-bit).app"
```

Then click **Continue → Add**, pick your interface for MIDI In and MIDI Out, and click **Add → OK**.

> **Tip:** plug in the USB-MIDI interface *before* starting the app. Java only sees MIDI devices that were present at startup.

## Testing without an amp

[`test/fake-flextone`](test/fake-flextone/src/fake/FakeProvider.java) is a `javax.sound.midi` provider that pretends to be a USB-MIDI port with a Flextone II attached. It answers identity requests and patch-dump requests and logs everything the editor sends:

```bash
./build-mac.sh path/to/dmg          # builds build/Line6Edit.jar
scripts/run-with-fake-amp.sh
```

```
[l6shim] identity reply F0 7E 00 06 02 00 01 0C 00 00 00 02 30 32 32 30 F7
Scan: found device 0x00000200 (Flextone II 2.20) on MIDI ports: Fake USB MIDI
Connected to Flextone II version 2.20
APP->AMP: C0 01          ← program change when a tone is selected
APP->AMP: B0 0E 2A       ← turning the BASS knob (CC 14)
```

`build-mac.sh` also runs on Linux (it uses `7z` instead of `hdiutil`), which is how the project was developed and tested.

## Status

| | |
|---|---|
| ✅ Starts on 64-bit Java 8 and 21 | tested |
| ✅ Port listing, device detection, patch download, live knob edits | tested with the simulated Flextone II |
| ✅ Patch upload SysEx path (split SysEx reassembly) | tested with `test/SplitTest.java` |
| ✅ macOS-specific code paths (menu handler, folders) | tested by simulating `os.name` |
| ⏳ Real Flextone II + USB-MIDI cable on macOS | first hardware test pending, please report! |
| ❌ USB-connected devices (PODxt over USB, etc.) | need Line 6's kernel driver; not supported |

Found a problem? Open an issue and attach `~/Library/Logs/Line 6 Edit 64-bit.log`. It contains the complete MIDI trace.

## Repository layout

```
build-mac.sh                 one-shot build: dmg → patched .app
patcher/src/Patcher.java     ASM bytecode patcher
shim/src/l6shim/Natives.java pure-Java replacement for the native libraries
shim/src/com/apple/mrj/      MRJ API stubs
scripts/launch               app launcher (finds Java, logs)
scripts/Info.plist           app bundle metadata
scripts/run-with-fake-amp.sh run against the simulated amp
test/fake-flextone/          simulated Flextone II (MIDI provider)
test/SplitTest.java          SysEx-splitting regression test
test/MacSim.java             runs the macOS code paths on Linux
```

## Legal

This is an independent compatibility project. It is not affiliated with or endorsed by Line 6 / Yamaha Guitar Group. *Line 6*, *Flextone* and *POD* are their trademarks. The repository has **no** Line 6 code, binaries or decompiled sources. You supply your own copy of the freely downloadable installer, and the build patches it on your machine for interoperability.

The code in this repository is released under the [MIT License](LICENSE).
