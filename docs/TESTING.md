# Testing on the phone

You need only the phone: no computer, no USB, no developer mode.

## Install or update

> **Temporarily unavailable:** APK downloads are paused until the redistribution clearance for the Hexagon NPU
> libraries inside the APK is settled (see [ROADMAP.md](ROADMAP.md)). The former `dev-latest` link no longer works;
> a new link will be given in the README when downloads return. The steps below apply then.

1. Open the APK download link from the README in the phone's browser.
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

## What to test (milestone 3: first song on the phone)

The engine runs on the CPU for now. It is slow, and the first run is to see that it works at all.

1. **Models** (section 3): tap *Download* for **YuE2-3B-Q5_K_M** (2.6 GB) and for the
   **VAE** (0.5 GB). Use Wi-Fi. Each file is checked against its SHA-256 after downloading;
   that takes a little while and is shown as "checking SHA-256". If the download stops, tap
   *Download* again and it resumes. Wait for "✅ installed and verified" on both.
   If you already have these files, *Import model file…* copies one in and checks it the same way.
2. **Generate** (section 4), first test: *Load sample song*, leave **Duration 30** and **Flow
   steps 32**, and tap *Generate*. Keep the app open. The screen stays on, and the stage and
   time are shown. When it is done, tap *Play / stop*.
3. If that works, try your own song, but with a short duration first (for example 30–60 s;
   it is cut there). *Use score length* sets the duration to the whole song.
4. **Speed test** (build 8+): choose *CPU threads* 4, tap *Quick speed test*, wait for it to finish,
   then do the same with 6 and with 8. Each takes a few minutes and uses the built-in sample, not
   your song. Then copy the log. It shows how long each stage took and whether the phone slowed
   down from heat.
5. A failure or crash is logged. Copy the log either way, because the timings of each stage are
   what we need for the NPU work.

## What to test (milestone 4: NPU, build 11 and later)

1. Section 4 now has **Device**: *Automatic (NPU, else CPU)*, *NPU only* and *CPU only*.
2. Choose **NPU only**, CPU threads **8**, backbone Q5_K_M, and tap *Quick speed test*. If the NPU
   cannot start, it fails straight away at stage "device" with the reason; copy the log.
3. If it works, the result shows "on the NPU (HTP0)" and one line per stage (LM, NAR, VAE) saying
   how many operations ran on HTP0 and on the CPU. Then run the same test with **CPU only** for
   comparison (about 67 s with 8 threads in build 8).
4. If both work, try your own song with *Automatic*, 30 s first.
5. Copy the log after each run. The `engine.device` and `engine.placement` lines are the evidence
   of what ran on the NPU.

## What to test (build 15: NPU fixes)

Ideally not while charging, so heat readings compare fairly.

1. Section 4 has a new **NPU power** setting: *Burst* (as before), *Sustained* and *Balanced*.
2. **Quick speed test** with *NPU only*, Q5_K_M, Burst. Compare with build 11 (11.2 s in total,
   VAE 1.56 s). The VAE placement line should show far fewer splits than before (135–153).
3. Tap **Estimate memory** with your song at Q8_0 and 167 s: it should say it fits. Then try
   300 s: it should say it does not fit and name the longest duration that does. Generating at
   300 s with NPU only should fail straight away at stage "preflight" with the same message.
4. Your full song (167 s, Q8_0) on **Sustained**. Compare total time, VAE time and the thermal
   state with build 11 (504 s; VAE 90 s; "severe"). If time allows, once more on Burst.
5. Copy the log after each run. New lines: `engine.preflight`, `ggml-hex: ... power mode`, and
   `[Placement] LM: CPU mul_mat ...` (which matrix multiply still runs on the CPU, and why).

## What to test (build 17 and later)

1. **Quick speed test**, NPU only, Q5_K_M. The `[Placement] LM` line should no longer show a CPU
   `mul_mat` (the music-token head is now its own tensor), and the VAE line should show fewer CPU
   ops than build 16 (`ADDx14 MULx28`).
2. Format has two new choices, **flac16** and **flac24** (lossless). Try one short run; Share
   should offer it as audio/flac. The log has an `engine.flac` line with the sizes.
3. Your song: tap **Use score length** again. It now leaves room for an ending (162.6 s →
   188 s). Optional: add an `[Outro]` section to the lyrics (and outro bars to the ABC), since the
   song check now mentions it. The log has an `[Ending]` line: either the model ended the song
   itself, or the cap came first and the last seconds were faded out.
4. **Two NPU sessions (new, experimental).** Section 4 has **NPU sessions**: *Automatic* (as
   before for anything that fits one session), *One*, *Two*. First run the **Quick speed test**
   with *Two sessions* (NPU only, Q5_K_M). The log should show `[Engine] two NPU sessions`,
   `[Split] LM weights: ... MB on the first session, ... MB on HTP1`, the same for the KV cache
   and the NAR, and the result "on the NPU (two sessions, HTP0+HTP1)". Compare its time with the
   one-session speed test.
5. If that works: **Estimate memory** for your song at Q8_0 and 360 s. With Automatic it should
   say it fits two sessions. Then generate it (Sustained). This is the 6-minute Q8_0 case.
6. Copy the log after each run.

## What to test (ending)

1. Section 4: leave **End the song with the score** ticked, tap **Use score length**, and generate a
   song that has your own ABC. The log has an `[Ending] ending with the score` line and, if it
   worked, `[Ending] the model ended the song itself at ... s`, close to the score's length.
2. Listen to the last 20 seconds with the player at the bottom of the screen: does it finish
   without going back to the last chorus, and does the last note sound finished?

Outro redraw (not yet run on the phone): use a song with your own ABC, `% section` comments, matching
`[Section]` lyrics and an instrumental outro of at least 4 s. The log shows `[Ending] short outro prompt`. If the
model sings in the outro it adds `singing in the instrumental outro ... drawing again` (with the try number) and
`outro drawn again ... put back in memory`. Listen for: no singing after the last line, a smooth
join right after the last line, the whole last verse, and a full outro. `an instrumental part runs on`
means an interlude went on too long and the song was drawn again from just before it.
`section 5 of 17: own words ..., earlier words ...` appears once per sung section from the second on. `the song sings an
earlier section ... drawing again` means a verse was skipped; `the song sings through an interlude` means the interlude came a section late.
`the last sung section starts at ... outro moved by ...` shows how late the song runs: it may end that much after its score. Note how long the pause at each `section` line is.

## What to test (fixes and lyrics)

Done on the phone on 2026-12-16: 1, 2, 4, New ending once (3), and opening Lyrics (6). Open: 5, and the buttons in 6.

1. Section 4: **If it sings in the outro, or skips or repeats a section** set to *Tell me, and let me choose*. Make a song with your own ABC.
   It should finish without drawing again; the log says `left as it is` for each fault, and the song lists them in section 5.
2. Section 5: **Fix / new ending**, then **Fix**. The log has `fixing a finished song`, the section checks, then `drawing again from`.
   Note how long it takes before the music tokens start. Both songs should be in the list, the new one titled `Fixed:`.
3. The same button, **New ending**, twice: two different outros after the same last line. Listen to the joins.
4. **Fix** on a song with no faults: "nothing to fix", and no new song in the list.
5. The same on a song made in *full* mode with an empty ABC box.
6. **Lyrics** on a song: Copy, Share and Use in section 2.

## What to test (heat)

1. Make two or three songs in a row with **When the phone gets hot** on *Slow down*. Section 4 shows a heat line while it rests, and the result says
   for how long. The log has `[Heat]` lines. Note whether it ever reaches "severe", and whether a pause there ends.
2. The same with *Stay cooler*.
3. Start a song while the phone is hot: it should ask first.
4. While it rests the screen goes dark; a touch lights it for 20 s.

## What to test (queue)

1. Put two or three songs in the queue with **Add to queue**. Section 4 lists them and says what it waits for (heat status and battery temperature).
2. Leave the phone, screen off if you like: each song should start by itself once the phone is cool, and finish.
3. **Pause** one: the queue waits; **Continue** goes on with it, then the queue goes on.
4. Close the app from the recent apps list while songs wait, and open it again: the queue is still there and goes on.

## What to test (tags)

1. **Edit tags** on a song: change its title, fill in artist, album, track, year, genre, and add a field of your own. The list shows the new title
   and artist; **Details** shows all of them.
2. **Save to Music** and open the copy in another music app: it should show the title, artist, album and track. Do it for an mp3, a wav and a flac song.
   Android's own media library (which most music apps use) reads mp3 and flac tags but none in a wav, whatever their form; desktop
   apps read the wav's tag.

## What to test (Pause button)

Not yet run on a phone.
1. Start a song and tap **Pause** while it writes music, and again while it shapes the sound. Within about 20 s it should say *Paused*; the log's last
   memory samples should drop and other apps should be quick. Tap **Continue** (the same button) and let it finish.
2. The same with **Pause** in the notification, with the app in the background.
3. Pause in the first seconds, while the model loads: Continue should start the song from the beginning.
4. Pause, close the app, open it again: section 4 should offer Continue.

## What to test (unfinished songs)

1. Start a song and tap **Cancel**, or close the app from the recent apps list, once while it writes music and once while it shapes the sound.
2. "My songs" lists it as *Not finished* with how far it got. **Continue** goes on from there; the log has `[Checkpoint]` lines. When it is done, it
   becomes a normal song. Listen for anything odd around the place where the music was stopped.
3. The same for a song whose score the model writes, and for a FLAC song.

## What to test (long songs, song files, melody)

1. A song of three minutes or more: the log says `1 chunk`, and the sound does not change suddenly near 2:45.
2. Section 2: **Play / stop melody** plays the score at once. A score with a mistake says what is wrong instead.
3. **Save to Music** a song, then load it with **Song file made here…** in section 2: style, lyrics, score, mode and seed come back.
   Try mp3 and flac. A music player that shows lyrics should show them.

## What to test (scores)

1. Section 5: **Score** on a song shows its ABC. **Copy**, **Share** and **Use in section 2** should work. Also make a short
   song in *full* mode with an empty ABC box: its score, written by the model, should appear the same way.
2. Section 3: download the two optional files (MERT and SheetSage2, 1.0 GB together).
3. Section 2: **Score from a recording…**, pick a song file. Progress is in section 4; it runs on the CPU and may
   take several minutes. Then **Show score**, **Use in section 2**, **Check song**. Note the time and whether the melody is right.
4. Start another one and tap **Cancel**: it should stop at once and say it was cancelled.

## What to test (My songs)

Every finished song is kept in section 5, **My songs**, until you delete it.

1. **Play / stop**, **Share** and **Delete** work on any song in the list, not only the latest.
2. **Use in app** loads that song's style, lyrics, score, mode and seed into section 2, and its length, flow steps and model into section 4, after asking. **Details** shows all of it, with Copy, Share and Play.
3. **Save to Music** copies the song to Music/YuE2 Lab. Do this for songs you want to keep if you
   ever uninstall the app, because uninstalling removes the list.

## Send the results

Tap **Copy log** and paste it into our chat. That's the easiest way. Or use **Share log file**
(a .zip, for example to Drive or email) or **Save to Downloads**.

The log records every step: when it started, how long it took, what it found, and any error.
It includes the previous session too if that one crashed, so a crash is never silent. Your
lyrics and ABC are not copied into the log (the engine's own messages are checked for song
text, which is removed): only their length, a short hash, the section names
and, for an ABC error, the few characters where it failed. The device report does include the
phone model and system details.
