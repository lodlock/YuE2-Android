# Testing on the phone

You need only the phone: no computer, no USB, no developer mode.

## Install or update

1. Open **https://github.com/lodlock/YuE2-Android/releases/download/dev-latest/yue2-lab.apk**
   in the phone's browser.
2. The first time, Android asks you to allow installs from your browser. Allow it for that browser.
3. Open the downloaded file and tap **Install** (or **Update**). New builds install over the old
   one and keep your saved song inputs.

The top of the app shows **Build N (commit)**. Quote it with every report.

The app id is `com.postcog.yue2`. The very first test APK (build 0, sent through the chat) used
an older id, so it shows up as a separate "YuE2 Lab". Uninstall that one.

If Android says "App not installed", uninstall YuE2 Lab once and install again. That only
happens if the signing key ever changes.

## What to test (milestone 1)

1. **Device check**: tap *Run device check*. The first lines are the verdict: SoC, Hexagon
   version, HMX, unsigned PD, GenieX status and RAM. This tells us how the NPU work will go on
   the OnePlus 15 (SM8850, expected Hexagon v81).
2. **Sample song**: tap *Load sample song*, then *Check song*. It should say ✅ Ready.
3. **Your song**: paste or open your lyrics and ABC (*Open lyrics file* / *Open ABC file*), set
   mode **full** if your ABC has chords and **melody** if it does not, and tap *Check song*.
   Errors say what part of the ABC is outside YuE2's native format.
4. *Strip chords* and *Show prompt* show what the model would be given.

## Send the results

Tap **Copy log** and paste it into our chat. That's the easiest way. Or use **Share log file**
(a .zip, for example to Drive or email) or **Save to Downloads**.

The log records every step: when it started, how long it took, what it found, and any error.
It includes the previous session too if that one crashed, so a crash is never silent. Your
lyrics and ABC are not copied into the log: only their length, a short hash, the section names
and, for an ABC error, the few characters where it failed. The device report does include the
phone model and system details.
