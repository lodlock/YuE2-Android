# Agent handoff

## Pick up here (updated 19 Dec 2026)

Follow [AGENTS.md](AGENTS.md) (the rules for any agent, 18 Dec 2026). Read this section, then `DEVELOPMENT_INDEX.md`, `docs/BUGS.md`, `docs/ROADMAP.md` and
`docs/TESTING.md`. Everything below this section is the evidence record, newest milestone first.

**Branch:** `main` (public repo; all development is on `main`). A push does **not** build or
publish by itself (owner's decision, to save CI minutes).
- Working where the project can be built locally: build there, install over adb, and do not use CI.
  The owner decides when a build deserves a release.
- **APK publishing is paused** (19 Dec 2026): the `dev-latest` pre-release and tag were deleted after a private
  archive, and no APK is published until the Hexagon library redistribution clearance is settled and the owner
  approves. Do not push a commit with `[apk]` in its message until then. (Mechanism, for later: a push whose last
  commit message contains `[apk]` makes CI test, build with the NPU backend and publish `dev-latest`.)
- History: on 19 Dec 2026 the AI-assistant identity on 22 published commits was corrected to the owner's (metadata
  only; trees, messages and dates unchanged); all hashes from before that date changed. The old-to-new map and the
  original history are kept privately; see the twenty-first round below.
- Local builds: set `YUE2_BUILD_NUMBER` to the installed build's number, not higher than the latest CI
  run number, or the phone will refuse the next CI build as a downgrade.

Run #22 (`04da4a5`) failed once within seconds of starting the Gradle
step and passed unchanged on re-run; the first failure's log was not read.

**Rules from the owner**
- Prefer MIT. geode (AGPL) is for reading only; never copy its code. Do not touch the Vesta repo.
- Never log lyrics or ABC: only lengths, hashes and section names. Never commit the owner's songs,
  inputs or the LODNARB reference document.
- The repo is public: no local paths or details of anyone's computer in committed files.
- Never fall back to another device silently. Do not mark untested rows as passed.
- No AI attribution trailers in commits. Commit only when asked.
- Phone: never uninstall `com.postcog.yue2` or install an APK signed with any key but
  `keystore/dev-debug.jks` (the installed models would be lost); only builds with the Hexagon
  backend. Ask before full-length songs; watch thermal status and cancel at "severe".
- Keep this file current enough that any agent can continue from it.

**Works now:** songs on the NPU with one or two sessions, FLAC, the song library, the player bar.

**Ending, state of 16 Dec (read this first; the first push design below is superseded).** The owner
heard the 165.2 s song: instrumental outro, then the chorus came back at 2:42 and was cut off. So:
- **New rule (built, host-tested, not on the phone yet):** `EndingPlan` gives a 0.6 s window that closes
  at the score's end, or 1.2 s after the last written note or chord when the score ends in up to 4 s of
  silence (the owner's last bar is empty, and the chorus re-entered there). The end token gets +10 in the window and
  is forced at its close; a forced end gets a 1 s fade. Songs that finish by themselves do so
  within about 1 s of the score's end (4 synthetic songs, 72 to 120 bpm, 29 of 32 ended by themselves).
- **Remaining problem: the outro is often skipped altogether.** With fresh seeds (Q5_K_M, GPU) the
  model sings the chorus again 1 to 3 s after the last sung note. Counted by speech recognition on
  the rendered tail:

  | Change | Singing came back: outro redrawn | whole song fresh |
  |---|---|---|
  | none | 9 of 12 | 8 of 10 |
  | no `[Outro]` tag / `% interlude` instead of `% outro` / fuller outro melody | 10, 8, 8 of 12 | |
  | `[Instrumental Outro]` | 4 of 12 | |
  | `[Outro]` + line `(instrumental)` | 3 of 12 | |
  | `[Instrumental Outro]` + line `(instrumental)` | 1 of 12 | **4 of 10** |
  | words removed from the prompt once the last sung note is over (re-prefill) | 12 of 12 | |

  The last row shows the model copies its own earlier music, not the lyrics text.
- **Next idea, feasible in a first check:** notice singing in a part the score marks as instrumental,
  trim the KV cache back to the outro's start and redraw with another seed. A linear probe on the
  music-token embeddings, trained on one song's own score, already separates outro from singing. A
  general one needs many generated songs. The owner approved shipping a small detector trained on
  YuE2 output (16 Dec). The model is CC BY-NC and this repo MIT: keep the detector in its own file with its
  origin stated. The owner may change the repo's licence later, wants one as compatible with
  others as possible, and has parked that decision.
- **Redraw an outro that sings (built locally, 93 tests pass, host-tested on GPU; NOT on the phone
  yet):** `yue2_outro.h`, `yue2_sung_table.h`, patch `yue2-end-push`, `EndingPlan.outroStartFrame`,
  `OutroRequest` (yue2-core). The table scores each music code as sung or instrumental: a linear probe on
  the token embeddings, trained on 139 synthetic songs (none of the owner's), labelled by speech
  recognition. Held-out AUC 0.97 over 2 s. When the outro sings, the music is cut back 4 s (then 2, 6)
  before the last sung note and drawn again with a **short memory**: the prompt holds only the last sung
  section and what follows (score and lyrics, cut by `OutroRequest` at the `% section` comments), and the
  music from that section on. Up to 12 tries. Then the whole song is fed back into the KV cache in parts of 1,024
  tokens, because the acoustic stage reads it. Without a usable cut (no section comments, lyrics that do not match)
  it redraws with the whole song in memory, which works far less often.
  Fresh full songs with the owner's original lyrics (GPU, Q5_K_M; 8 of 10 sang in the outro
  with no redraw), judged by speech recognition:

  | Redraw | Songs singing in the outro | Full outro kept |
  |---|---|---|
  | whole song in memory, from the last sung note, 24 tries | 0 of 10 | 3 of 10 (the rest stopped at 147 s) |
  | same, also lowering "sung" tokens | **7 of 10** (it fooled the detector; dropped) | 3 of 10 |
  | whole song in memory, later tries 2, 4, 8 s earlier | 0 of 10 | 5 of 10 |
  | **short memory (current code)** | 1 of 20 (final second, seed 8) | 20 of 20 (19 with one redraw), but see below |

  **The owner listened to 3 of those 20 (seeds 0, 8, 9), so the last row is too kind:**
  - seed 0: the last sung word is held and changes notes (the redraw sings the end of the line again).
  - seed 8: good, but the final second sings a few words. The recogniser had reported them and they
    were wrongly put down as an artefact. The detector averages 2 s, so it cannot see singing that starts this late.
  - seed 9: the last verse is lost. This take was already about one section behind by 80 s (34 % of the
    lyrics sung, 50 % in the others), and the cut at the score's last sung note removed words still to come. The outro itself is good.
  - Owner's idea to test next: mark the outro as another instrumental block (`[Interlude]`,
    `[Instrumental Break]`) instead of `[Outro]`.
  The detector was right to reject: 14 of 15 rejected outros had words in them.
  Single redraws judged by the detector: whole memory 5 of 120 clean; short memory from the last sung note
  53 of 120; short memory from 4 s earlier 105 of 120. The last two verses as memory failed every
  try in one of the ten songs, so use the last section only.
  Only this one song was tested end to end. Phone cost is an estimate: about 10 s per redraw plus about 13 s to
  put the song back.
- **Second round, after the owner's listening (built locally, 95 tests pass, GPU only; not on the phone).**
  All in `yue2_outro.h`:
  - Held last word: the cut now falls in the gap after the last line (the most instrumental 0.8 s around the
    last sung note, `yue2_outro_gap`). It matches the recogniser's end of the last line within about 1 s in
    9 of 10 takes; a fixed 4 s landed inside the line.
  - Words in the final second: a 0.6 s window is checked in the last 1.4 s before the stop.
  - Lost last verse (seed 9): its interlude ran 30 s instead of 8. When nothing is sung for the score's longest vocal
    rest (`EndingPlan.restFrames`) plus 4 s, the song is drawn again from 1 s (then 4 s) before the rest. Starting
    inside the rest failed 6 of 6. The trigger fired on the 2 real cases among 90 takes and on no other.
  - Result: seeds 0 to 19 (seed 9 with the final rest rule) and 20 new seeds: 40 of 40 keep a full outro; the
    detector finds no singing in them. The recogniser still reports words in the last moment of a few songs
    with impossible timings (many words in one instant); the owner heard none in the one such song they played.
    Seed 9 sings everything on time now.
  - **Owner's verdict on seven of them:** seeds 0 and 8 fixed; seed 22 "all around pretty good"; both `[Instrumental]`
    samples "work well"; seed 9 has its verse back and a nice ending, but **an extra line is sung after the last verse**
    (from about 142.5 s: the lyrics ended 4 s before the score's last note, and singing is only refused after that
    note); seed 26 loses the whole last verse, as measured.
  - **Open:** seed 26 repeats a section before the interlude, runs one section late and loses its last lines. A take that
    sings the wrong section cannot be seen by a sung/instrumental check. About 1 in 40.
  - **Not covered while it is being made:** a song whose score the model writes itself has no `EndingPlan` (the app does not know
    the score when the job starts). "Fix / new ending" covers it afterwards (fifth round).
- **Third round: extra line and lost verse (GPU only; heard by the owner).**
  - Extra line (seeds 1, 9, 18, 28): the lyrics ended up to 4 s before the score's last note and the model filled the
    notes left over. Nothing may be sung after the cut now, and retries start up to 3 s earlier with a prompt whose
    last sung bars are rests (`EndingPlan.restedRequest`): 0 to 2 of 16 tries were clean with the notes, 12 to 16 of 16 without
    (seeds 1 and 9; seeds 18 and 28 also needed the earlier cut).
  - Lost verse (seed 26): the model skips the verse after the interlude and runs one section late. `yue2_section_check`
    runs when each section's time is over: the model rates those music tokens under a prompt of only that section and of
    the two before it (`EndingPlan.sections`; patch `yue2-side-pass` runs this in free KV rows, so no extra memory).
    Behind by more than 0.3 per token: drawn again from before the previous section and its interlude. Late songs
    scored -0.5 or lower, the others -0.14 or higher (40 songs), and 0.01 or higher in the 28 below.
    Needs sung sections and lyric blocks that pair up one to one; otherwise the check is off.
  - Result, 28 songs (8 problem seeds, 20 new): both late songs (26 and new seed 62) rescued at the first try; the recogniser
    hears no line after the lyrics in seeds 1, 9, 18, 28. 26 of 28 look right.
  - **Open:** seed 61 sings about 2 s late, so its real last line counts as outro singing; after 9 tries it
    loses the last 5 % of its words. Seed 49 also needed 9 tries and may have a word at the very end.
  - **Owner's listening (2026-12-16):** seeds 9, 18, 28: no extra line, natural endings. Seeds 62 and 70 right.
    Seed 26: the verse is back, but the interlude now comes one verse later than the score says. Seed 49: the last two verses
    are crammed together (part of each is missing). Seed 61: the whole last verse is replaced by made-up words, so it is
    worse than the recogniser suggested. All three passed the section check: it cannot see a misplaced interlude, two
    verses squeezed into one, or made-up words.
- **Fourth round: late songs and the moved interlude (97 tests pass; on the phone; heard by the owner).**
  - Cause of seeds 49 and 61: both takes were complete before the redraw touched them. They only ran 5 to 6 s slower than
    the others, and the cut landed inside their last verse. `yue2_outro_align` now finds where the last verse starts (the
    point where the music stops fitting the previous section's words and starts fitting its own) and expects the end
    as much later as in the score. A late song gets its outro and its end moved by as much, so it can be longer than
    its score (162.6 s for 160.4 s, and 180.8 s for 172 s in the second song). Needs two last sung sections next to each other with different words.
  - Seed 26: the model sang through the interlude and rested in the verse after it. Now drawn again when an interlude
    sounds more sung than the section after it (by 0.2; 0.44 in that take, -0.13 or lower in good ones).
    A fixed limit fails: it fired on most takes of the second song below, whose singer is soft.
  - Owner's song, GPU: seeds 26, 49, 61, 9, 18, 28, 1 and 60 to 79 all sing every verse and keep a clean outro by the
    recogniser, in 1 or 2 outro redraws (seeds 49 and 61 used to need 9).
  - **Second song** (`tools/host-harness/songs/river.json`, written for this: 92 bpm, G major, 8-bar sections, a bridge, last
    section a repeated chorus): 14 takes. The -0.3 limit holds: the two takes it fired on were really late (-0.37 or lower), all
    others -0.15 or higher. One was rescued; seed 7 stayed 9 s late in all 6 tries and now simply ends 9 s later, complete.
  - **Owner's listening (2026-12-16):** seeds 26, 49 and 61: interlude in the right place, last two verses right. Seed 28: the late
    sounds are brass. Third phone song: the join of the redraw is smooth. Second song: seed 7 (9 s late) is the same all
    the way through, but seeds 2 and 13 suddenly change their music near the end (seed 2 at about 2:44; neither was redrawn there).
  - **Covered since the sixth round:** in 7 of those 14 takes the model plays the 4-bar bridge without singing it (and in seed 10 also the verse after
    the interlude). The checks of that time missed it: its music still fits the bridge's prompt best. The sung score does separate
    them (-0.08 or lower against -0.06 or higher, other sections about 0.04), but a limit from one song is not safe:
    in the owner's song a good take has a section 0.2 below its neighbours (seed 49, section 6).
  - **On the phone** (NPU, Q8_0, 32 steps, the owner's song; seeds 831001 to 831003): the NPU runs the section checks, about 1 s
    each, all 113 LM matmuls on HTP0. 492, 488 and 488 s in total; all lyrics and a clean outro by the recogniser in
    all three. The third sang in its outro: one redraw was enough, and putting 7,736 tokens back took 3.5 s.
    Thermal moderate at worst (39.7 °C, third song in a row, charging). A section or interlude redraw has not happened on the phone yet.
- **Fifth round: fixes as a choice, and lyrics (owner's ideas; 98 tests pass; run on the phone, see the sixth round).**
  - Setting "If it sings in the outro, or skips or repeats a section" (`FaultMode`): **ask** (the default) finishes the song as it is
    and reports the faults; **auto** draws again while making it, as before. The faults are in the result, in `info.json`, and under the song in
    My songs.
  - **Fix / new ending** on every saved song with a score (`SongFix`, `EngineSections.startFix`): a new job that starts
    from the saved music tokens, runs the checks over them without generating, and draws again from the first fault
    (`yue2_redo_scan`), or keeps the song up to its last line and draws a new outro. The result is a song of its own
    (`versionOf`), so the owner keeps either or both. Each request uses another seed. A clean song ends at stage `nothing_to_fix`.
  - This also covers songs whose score the model wrote: the saved score is used. 4 such songs on GPU: three were cut at 200 s
    with singing or a long rest; all three were fixed and end with their score (204 to 225 s); one had nothing to fix.
  - New fault found by the fixes: a redraw skipped a verse, so the song ran one section ahead. The section check now also
    compares with the next section: -0.53 or lower ahead, -0.08 or higher in good takes (same -0.3 limit). Each faulty
    section has its own 6 tries. 15 of 15 fixes (seeds 26, 49, 62; five versions each) then sing every verse. One more pass per section.
  - **Owner's listening (2026-12-16):** seed 26 fixed: vocals right, the tempo changes just before the last verse but it works.
    Seed 60: the original's humming outro, the fix and the new ending are all different and worth choosing between. Seed 65
    (no fault): the new ending stops on a note instead of fading, a matter of taste, so it is worth offering. Model-written
    score: the original stops abruptly, the fixed one ends at a better point.
  - **Lyrics** button in My songs: the words the song was given, with copy, share and use in section 2. They are not
    transcribed from the audio: words the model makes up itself are not shown. That needs a speech recogniser (idea:
    whisper.cpp, MIT, as an optional download like the transcriber).
  - Second song's sudden change at 2:44: no fault of the redraw. (The first explanation here, that the model winds down by
    itself, was wrong: see the seventh round.)
- **Sixth round: sung sections played without their vocal (check 6, fault `unsung`).** The second song's bridge was
  played but not sung in 7 of 14 takes. The section's music is now also compared with a prompt that has no words and rests for
  its notes (`SectionCheck.unsung`). Own minus unsung: 0.09 or less in the unsung sections, 0.12 or more in that song's sung
  ones, 0.29 or more in the owner's song; limit 0.1 (`YUE2_UNSUNG`). The margin is thin for a soft singer, calibrated on two songs.
  GPU: no alarm in 33 takes of the owner's song. Fixing the second song: 8 of 14 takes had a fault, 7 of them then sing the
  whole bridge (one also gets its skipped verse 3 back); seed 12 used all 6 tries and sings other words there. One more pass per section.
  - **Rounds five and six on the phone** (local builds 29 and 30, NPU, Q8_0, 32 steps, the owner's 160 s song; nothing failed):
    New ending on seed 831002 (build 29): 249 s. Fix on it: "nothing to fix" after 29 s, no song made. Seed 831003 in ask mode (build 30):
    502 s, all 17 sections pass, outro singing at 148.8 s reported and left alone (a transcript has the chorus again). Fix on that song: 289 s,
    31 s of it for the checks, one redraw; the transcript has no chorus after the last verse. Originals and new versions are all in My songs.
    Battery 38.8 °C and thermal moderate after the two jobs back to back. Lyrics was opened; its Copy, Share and Use were not tried.
    Not seen on the phone yet: an `unsung`, `section` or `interlude` fault and its fix, a song with a model-written score, auto mode in this build.
- **Seventh round (2026-12-16): the sound is rendered in one piece (Y-29), the song's inputs travel in its file, and the score can be played.**
  - **Owner's listening to round six:** phone join at 2:26 smooth; the new ending fits the song; the second song's bridge is sung naturally,
    but every version, redrawn or not, changes its sound at about 2:45, "as if two songs were spliced together".
  - **Cause (Y-29):** yue2.cpp cuts the acoustic stage into pieces of `(context - prefix - 3) / 2` frames and takes "context" from the KV
    cache size. The app makes that cache as small as the job allows (10,240 here), so the cut fell at 4,139 frames, 165.6 s, and the
    second piece was rendered without hearing the first. The NAR only reads the prefix rows from the cache; its own block is never stored
    there. Patch `yue2-one-piece.patch` (`pipeline.h`, `nar.h`) counts that block against the model's 24,576 instead. No extra cache.
    The owner's own song (160 s) was never long enough to be cut. Longer phone songs before this build were.
  - **Result on GPU,** same tokens rendered both ways, 14 takes: the jump in bass level across 165.6 s was 7 to 44 dB, and is 1 to 12 dB in one piece
    (music does change there); above 2.4 kHz 3 to 38 dB, now 0 to 10 dB. **Confirmed by the
    owner:** seeds 0, 10, 12 and 13 change at 2:45 before and are smooth in one piece; both phone songs (171 and 234 s) are smooth too.
  - **On the phone** (NPU, Q8_0, one session, 32 steps): Fix on the second song, seed 10 (build 31): 502 s, skipped verse and unsung bridge both
    found and redrawn (four redraws), 4,280 frames in `1 chunk`, 7.1 s a step.  New ending on a 234 s song
    (build 32): 516 s, 5,849 frames in one piece, about 13.2 s a step (time per step grows faster than the length), one session with
    1,232 MB of cache. It was the third heavy job in an hour, charging: thermal **severe** for the last samples, battery 39.9 °C. No song
    over 234 s has been rendered in one piece on the phone.
  - **Inputs in the file:** `AudioTags` (core) writes title, lyrics and a JSON recipe into mp3 (ID3v2.4), wav (`id3 ` chunk) and flac (Vorbis comment), key
    `YUE2_RECIPE`: `request` is yue2.cpp's replay request (style, lyrics, ABC, seeds, steps, music tokens), `details` is `info.json`. Written
    once after a song is recorded, and before Save to Music or Share for older songs (`SongLibrary.embed`). "Song file made here…" in
    section 2 loads them back. Anyone who gets the file can read them; the screen says so.
  - **Play / stop melody** in section 2, and "Play melody" in the score view: `MidiFile` (core) turns the score into a MIDI file that Android's own
    synthesizer plays (Vocal flute, Ins piano, chords strings). No download. Checked against the JDK's MIDI reader; plays on the phone.
  - On the phone (build 32): the melody plays; a song saved to Music and opened with "Song file made here…" loads its inputs; a score from a 60 s
    recording took 179 s on the CPU (4.6 GB peak memory, thermal moderate; started warm) with the right key and meter and 91 bpm for 92. Both
    optional transcriber files are now installed there. 105 tests pass. Not checked on the phone: tags in flac and wav (unit-tested).
  - Two test songs written by the agent were put into the phone's song list ("TEST river", "TEST long river"), plus the versions made from them.
- **Eighth round (2026-12-16): heat (owner's request).** 108 tests pass; builds 33 and 34 run on the phone.
  - Setting "When the phone gets hot" (`HeatMode`): **slow down** (default: rest 33% of each step's time at thermal moderate, pause at severe until
    moderate), **stay cooler** (33% at light, 100% at moderate, pause until light), **full speed**. `HeatGovernor` (core) holds the rules;
    the engine service feeds it Android's thermal status; the rest itself happens in the JNI cancel callback, which yue2.cpp calls before each music
    token, flow step and decoder tile (20 s of audio), so no patch was needed and the result does not change. Not covered: the transcriber,
    which has no such call (the VAE does, between tiles; an earlier version of this note said otherwise). After ten minutes of pausing without cooling, it goes on with 100% rest. The speed test always runs at full speed.
  - A heat note above the setting, a "The phone is hot" question before a song or fix when the status is moderate or worse, a line while
    resting, and the seconds rested in the result (`rested_s`).
  - Checked with simulated states (`cmd thermalservice override-status N`, then `reset`): slower, pause, resume, cancel and the question all work.
  - Measured, charging, new ending on the 234 s song twice in a row: first from 26.8 °C battery, 494 s, light at the end, 35.0 °C, no rest.
    Second at once after it: moderate from 117 s, 618 s with 124 s of rest, 12.7 to 16.8 s a step, never severe, 40.1 °C at the end and
    **still rising**. In the seventh round the same job was severe at 39.9 °C, but after other work, so this is not a clean comparison. A
    real severe pause and the "stay cooler" choice have not been measured. If 33% proves too little, raise it in `HeatGovernor`.
  - Ideas not tried: ADPF performance hints, switching the NPU power mode during a job (it is read once at the start), a queue that starts the next
    song when the phone is cool.
  - **The owner's ABC note, corrected:** with their tool the first songs came out without words because the melody stood in `V: Ins`; moving it to
    `V: Vocal` gave vocals. The song check now says so when the Vocal voice has no notes. Their song's outro already has rests in `V: Vocal`
    and notes in `V: Ins`, and the model still sang there, so that alone does not stop a repeated ending; the short-memory redraw does.
- **Ninth round (2026-12-16): unfinished songs, dimmed screen, pausing proven harmless (owner's questions).** 110 tests pass; build 35 is on the phone.
  - **Checkpoints**: patch `yue2-checkpoint` (generate.h, nar.h) + `yue2_checkpoint.h` + the end of `yue2_outro.h`. Next to the song the engine
    keeps `song.score.ckpt` and `song.music.ckpt` (tokens and all counters of the song checks, every 100 tokens and on cancel) and
    `song.sound.ckpt` (latents, after each flow step), each with a key, written to a temporary file and renamed. Starting the same job with the same
    `out_base` goes on from them. **A new counter in the song checks must be added to `yue2_each_counter`.** The VAE stage (30 to 45 s) is done again.
  - App: `SongLibrary.openJob` writes `job.json` (the whole job, with lyrics and score, in the app's private folder); `closeJob` removes it and the
    checkpoints when the song is done. A folder with `job.json` and a checkpoint is an unfinished song: "My songs" lists it with
    **Continue** and Delete, also after a cancel. Continue uses today's heat setting and otherwise the job's own settings. Speed tests are not kept.
  - Host (CPU, Q5_K_M): a song with an 8 s pause is **byte-identical** to one without. Killed during the sound: same tokens, audio about 30 dB apart.
    Killed during the music: kept part the same, then another valid take (first different token 27 after the restart), because tokens fed in
    one block round differently from one by one. Also checked: killed twice, killed while writing its own score, cancel, a damaged file, another job's file.
  - Phone (NPU, Q8_0, new ending on the 171 s song): force-stopped at 168 s of music and again after sound step 3 of 32; continued both times and
    finished at 171.6 s, levels as in the original. The owner listened: good from beginning to end. Not tested there: model-written score, two sessions, FLAC.
  - **Dimmed screen**: while the engine rests or pauses, the window's own brightness goes to 1% (no permission needed); a touch lights it for 20 s.
    Checked with simulated heat. The heat note and the result now say that waiting makes the next song faster.
  - `tools/host-harness` Harness: `-Dthreads`, `-Dnoabc=true`, `-Dpause_ms`.
- **Tenth round (2026-12-17): Pause button (owner's idea).** 110 tests pass, builds locally with the NPU backend; **not yet run on a phone** (the
  owner's phone is away for the evening).
  - "Pause" beside Generate, and in the notification: `Jobs.pauseGeneration` is a cancel that keeps the job even before the first checkpoint, so the engine
    process ends and its memory and the NPU are free. The same button reads "Continue" while a song is unfinished and takes the latest one.
    `SongLibrary.unfinished` now lists every folder with a `job.json`, also one without checkpoints (app killed while loading). Cancel still drops a
    job that has made nothing, and keeps one that has.
  - Host: paused while loading (nothing to lose), in the music, in the sound (same music after continuing) and in the decoder (stops between tiles;
    the decoder starts over, under 45 s).
  - Phone (build 36, 2026-12-17): Pause in the app right after the music was written stopped in 6 s, the engine process ended (only the
    app's own ~200 MB left) and the job was kept; Pause in the notification during the sound stopped in 3.4 s; Continue went on from sound steps
    14 and 2 to finished songs. Not yet on the phone: a pause while the model loads or writes music (host-tested, and a force-close in the music
    works on the phone). Found and fixed after build 36: while a continued song ran, "My songs" still showed its old Continue button
    (it only answered "already being generated").
- **Eleventh round (2026-12-17): song details (owner's request).** 112 tests pass; build 38 runs on the phone.
  - "Details" on each song in "My songs": title, date, how long it took and rested, the song it is a version of, length and ending, asked length, format,
    problems found, model, device, flow steps, seed, mode, where the score came from, then the style prompt, lyrics and score in full
    (`SongDetails`, runtime). Copy, Share (as text), Play, Play melody, and "Use in app".
  - "Use in app" (was "Use as base") now also sets the asked length, flow steps and model, so Generate makes the song again.
  - New in `info.json` for new songs: `score_generated`, `made_in_s`, `rested_s`; older songs show what is known.
  - Checked on the phone with the test river song: the view, and Use in app filling sections 2 and 4.
- **Twelfth round (2026-12-17): rename and tags (owner's request).** 115 tests pass; build 39 runs on the phone.
  - "Edit tags" on each song: title (renames it), artist, album, album artist, track, disc, year, genre, composer, comment, and fields of the
    user's own (`SongTags`, core: 1 to 40 letters, digits, spaces, `_ . -`, not a standard name). Kept in `info.json` (`tags`) and written into
    the audio file at once (`SongLibrary.retag`). mp3/wav: ID3v2.4 frames TIT2 TPE1 TALB TPE2 TRCK TPOS TDRC TCON TCOM COMM, own fields as TXXX;
    flac: Vorbis names (TITLE, ARTIST, ..., TRACKNUMBER, DATE). Writing again replaces the earlier tag, also in a wav (it threw before).
    `AudioTags.readAll` reads them back. Details shows them. Copies already saved to Music or shared keep their old tags.
  - Phone: renamed the test river song and set artist, album, track and a "Mood" field; ffprobe reads them all from the file.
- **Thirteenth round (2026-12-17): tags in other apps, and a queue.** 117 tests pass; build 41 runs on the phone.
  - Android's media library (what most music apps read) on "Save to Music" copies: mp3 and flac show title, artist, album, track, genre and year.
    It read the year only from ID3v2.3 `TYER` and Vorbis `YEAR`, so those are written as well. It reads **no tags at all from a wav**, neither
    ID3 nor RIFF INFO (probed with ffmpeg-made files); desktop apps read the wav's ID3. TESTING.md says so.
  - **Queue**: "Add to queue" beside Generate. A queued song is a song folder with `job.json` and `job.json.queued` (`SongLibrary.queued`,
    `newId`); `Jobs.checkQueue` starts the oldest every 30 s when nothing runs and `CoolDown.cool` (thermal none and battery at 34 °C or less),
    or one by hand ("Start now"). A pause holds the queue until Continue or "Let the queue go on"; a queued song that cannot start holds it
    too, with the reason shown. The keep-alive service stays while songs wait (`Jobs.keepAlive`), and a queue left from before goes on when the
    app starts. Fix / new ending cannot be queued yet.
  - Phone: two 20 s songs waited at simulated moderate heat, the first started 11 s after it ended, a pause held the queue for 40 s on a cool
    phone, Continue finished it, and the second then started by itself and finished. Test songs removed afterwards.
- **Fourteenth round (2026-12-18, no phone): fixes can be queued; Y-27.** 118 tests pass; build 42 built, **not run on a phone**.
  - "Fix / new ending" goes into the queue when a song runs or others wait; Generate while a song runs queues too. The "phone is hot" question
    now offers "Add to queue" beside "Start anyway".
  - Y-27: `NpuMemoryCheck` counts the NPU buffers measured for Q5_K_M (1,665 MB full head, 1,405 MB music rows) instead of the loaded size
    (1,543 / 1,300). Q6_K is raised by the same 8% and is still unmeasured; measure it when someone uses Q6_K.
- **Fifteenth round (2026-12-18, no phone): the module API.** 118 tests pass; build 43 built, **not run on a phone**.
  - The app's `Jobs` moved to `yue2-runtime` as `studio/Yue2Studio` (models, songs, queue, pause and continue, transcribe,
    library). A host implements `Yue2Host`: storage folder, `keepAlive(active, status)` (the lab's foreground service)
    and `admit(kind)`, which can hold a song back (for example while LODNARB's own model uses the NPU; the queue then
    shows "waiting: <reason>"). `snapshot()` gives the state as plain data for a bridge. `Yue2Api.VERSION` = 1.
  - The app uses it through `typealias Jobs`; its screens did not change. The keep-alive service now stops only on the
    idle edge (it was told on every change before).
  - docs/MODULE.md describes the API and the rules a host keeps. The owner: designs and theming come from the PostCog
    Template Engine (being tried in LODNARB), so the module has no UI of its own.
  - Phone, build 43 (2026-12-18): the hot warning showed Start anyway / Add to queue / Cancel; the song queued at simulated
    severe heat started 27 s after the reset; Generate while it ran queued a second song; Pause held the queue 35 s with no
    engine running; Continue finished the first, the second started and finished. Bug found: the keep-alive service did not
    start for a song waiting in the queue and stayed after all work ended (the lab's host stop re-checked state).
  - Build 45 fixes it: the host stops the service when told, idle counts only after 2 s (a queued song starting no longer
    stops and restarts the service, which Android may refuse in the background), and each change is logged as
    `keep_alive`. Phone: queued while hot with the app in the background, the song started by itself, the service was on
    from queueing to the end and stopped after. Test songs deleted; length set back to 192 s.
- **Sixteenth round (2026-12-18): Hexagon licensing audit.** docs/licensing/HEXAGON.md lists every component of the
  four DSP libraries and `libyue2engine.so` (DWARF of a `-g` rebuild, linker map, dependency lists).
  - Resolvable with Qualcomm's open source: QAIC glue (BSD-3-Clause-Clear; the SDK's `qaic` is the same 01.00.51), the
    only SDK function with its own code (`_HAP_debug_v2`, identical in qualcomm/fastrpc, BSD-3-Clause) and all CPU-side
    headers; `is_CDSP` / `domain*.h` by a few lines of our own.
  - Unresolved: inlined helpers from proprietary DSP headers (HAP_compute_res, HAP_dcvs, HAP_etm_config, HAP_perf,
    QuRT thread attributes), `initS.o`/`finiS.o`, a `math.h` helper and the compiler's output terms. The SDK agreement
    is not in the CI package (repackage.sh deletes PDFs and docs).
  - SDK is Community Edition 6.7.0.0 (its json says 6.7.0.1). NOTICE now carries QAIC's BSD-3-Clause-Clear text.
  - The app is not Snapdragon-only: the NPU is optional, FastRPC missing means a logged CPU fallback (untested on a
    non-Qualcomm phone).
  - Next: with the owner's OK install GHC 9.10.3, build QAIC at `a66a001`, regenerate and diff; experimental
    build with fastrpc headers in a separate folder; phone run. Clearance stays PENDING.
  - GenieX alternative (docs/licensing/GENIEX.md): AAR 0.13.0 ships libggml-htp-v73..v85 built with the same Hexagon
    Clang 21.0.04 (so the same SDK pieces), no licence files inside, POM = BSD-3-Clause + Qualcomm Terms of Use (website
    terms restricting distribution). Not compatible directly: GenieX's op numbering differs (RMS_NORM_MUL_GLU inserted,
    no SIN). Usable only with GenieX's whole ggml set (public ggml headers are identical). Not benchmarked (not cleared).
    QAIRT/QNN libraries in the AAR are proprietary and out of scope. Next: the owner asks Qualcomm the question in
    GENIEX.md.
- **Seventeenth round (2026-12-19): open Hexagon backend, branch `hexagon-open` (separate worktree, from `6d59191`).**
  Goal from the owner: an NPU backend built with no Hexagon SDK file, library or tool. The shipping build is untouched.
  State is in `tools/hexagon-open/README.md` on that branch. Nothing there has run on the phone yet.
  - lightforge-hvx (MIT, `18022c0`) builds for v81 with the open llvm-project 23.1.6 Hexagon toolchain, ready to push.
  - The `yhx` probe (`tools/hexagon-open/probe`, MIT, hand-written FastRPC as lightforge) tests the OS symbols the
    unsigned PD resolves, VTCM, QuRT threads + HVX locks, a 64 KiB user DMA DDR->VTCM, and an fp16 HMX 32x32x32 tile
    with and without a DCVS v2 vote. Built with 23.1.6 (no HMX) and with LLVM main at pin `68cfe8c4` (`YHX_HMX=1`).
    Run: `probe/run_on_phone.sh` (uses `/data/local/tmp/yhx`, delete afterwards).
  - HMX: 23.1.6 rejects `-mhmx`; LLVM main encodes **every** HMX form ggml uses (fp16 and int8 W8A8) plus the DMA,
    `dccleaninva` and `upcycle` instructions byte-identically to the SDK's clang 21.0.04 (`probe/hmx_encodings.S`).
    So the int8 path is not lost on the assembler side; the open build must pin and build an llvm-project main commit.
  - ggml-htp compiled `-fsyntax-only` with empty SDK headers + fastrpc BSD headers: no compiler feature missing; the gaps
    are only OS declarations (list in the README). No open declaration: `HAP_power_request_t` (DCVS v3, HMX v2 vote),
    `HAP_mem_request` / `HAP_mmap2` flags, `qurt_mem_cache_clean` constants; signatures to verify: `qurt_futex_*`,
    `qurt_sysenv_get_max_hw_threads`, `compute_resource_*hmx*`.
  - Next (phone): run lightforge's bench, then the probe (both builds), then on the current build a short song with
    `GGML_HEXAGON_MM_SELECT=2` to price the fp16-only fallback. If HMX runs without the v3 vote, write the open shim
    headers and port ggml-htp (keep SIN), hand-written `htp_iface` marshalling, SDK-free reproducible build, compare
    output and speed with the shipping build before replacing it.
- **Eighteenth round (2026-12-19): SDK-free ggml-htp builds (branch `hexagon-open`, worktree, uncommitted work on top
  of `7da805e`).** Details in `tools/hexagon-open/README.md` there. Still **nothing run on the phone**.
  - Probe extended: int8 W8A8 HMX known-answer test (ggml's v79+ path: u8 x s8, K 32, two bias banks, cvt.ub hi/lo,
    column-major store; 4 cases incl. negative products, all 2048 outputs must equal 32*a*w) beside the fp16 test;
    host-buffer mapping test (rpcmem + fastrpc_mmap, HAP_mmap and HAP_mmap2, DSP write + dccleaninva read back by
    the host); INFO now checks every non-libc symbol the open library imports (`RESULT info_ok`).
  - Full v81 DSP library (all 43 htp/*.c, SIN included) compiles and links with LLVM main `68cfe8c4` + release 23.1.6
    compiler-rt/picolibc headers, our MIT shim headers, quic/fastrpc BSD headers, a hand-written `htp_iface` skel
    (same wire format as QAIC 01.00.51) and one patch (`ggml-hexagon-open.patch`, `YHX_OPEN`). Imports are the shipping
    library's set (taken from its own dynamic symbol table) plus memmove. Reproducible: SHA-256 `5b8b63ea...` from two
    output folders; no local paths or vendor strings in the binary. QAIC/Haskell not needed.
  - Replacements for interfaces with no open declaration: DCVS v2 vote instead of DCVS v3/HVX/HMX votes; ranged
    dccleaninva over a batch's non-weight tensors and op outputs instead of the whole-cache flush; no extended
    (>4 GiB) maps, no PMU/ETM. Their effect on HMX availability and speed is unmeasured.
  - `hybrid-apk.sh`: build 45's APK with only `libggml-htp-v81.so` replaced, dev-key signed (same digest), same
    version code; made locally (not in the repo).
  - htp-ops-lib (source of ggml's hmx-utils.h): no licence file; author promised MIT in its issue #3 (Nov 2025), a
    porting-permission request (Mar 2026) is unanswered; 248 matching lines in our ggml are generic/hardware facts,
    42 more match Qualcomm-bannered files and sit in Qualcomm-authored MIT ggml files. Assessed low risk, not cleared.
  - Next (phone): lightforge bench; probe (both builds, `run_on_phone.sh`); hybrid APK short fixed-seed song vs build
    45 (tokens, audio, step time, ggml log). Then host side without the SDK, v73/v75/v79, full SDK-free APK.
- **Nineteenth round (2026-12-19): first phone session of the open backend (branch `hexagon-open`; work committed
  locally as `00928c3`, today's changes uncommitted).** Details and full hashes in `tools/hexagon-open/README.md`.
  - Guessed declarations removed or isolated before testing: no `HAP_mmap2`/`HAP_munmap2` (the open library maps
    with tinygrad's exact `HAP_mmap` prototype; ggml caps buffers at 1 GiB); the sysenv struct read is guarded
    (3..32, else stops with an error); the probe now uses the library's own power requests and cache code and runs
    ggml's exact compute-resource sequence. Open library rebuilt: SHA-256 `9b03504f...b159a08`, reproducible.
  - Found: ggml enables extended mappings (DMA64) by default on v81 and the app does not set
    `GGML_HEXAGON_DMA64`, so build 45's host code needs `GGML_HEXAGON_DMA64=0` with the open library (it refuses
    extended buffers with an error).
  - Phone (thermal 0 throughout): lightforge bench OK; probe INFO/THREADS/DMA/compute-resource/power/coherence all
    pass. The ranged cache maintenance is required (60,864 of 65,536 words stale without it) and exact with it; it
    costs about 158 us per 4 MiB each way.
  - **Blocker: `compute_resource_hmx_lock` returns 4** in every power mode (DSP log: `HAP_compute_res_hmx_lock:
    failed 4`), so neither HMX known-answer test ran. Unknown whether build 45 gets the lock in the app: ggml runs
    its HMX kernels without the lock when it fails, and its hwinfo "hmx 1" is a constant.
  - Rollback kit kept outside the repo (build 45 APK, SHA-256 equal to the installed one, data inventory without
    file names, on-phone settings copy); app data checked unchanged after the session. Test APKs built, both with
    `wrap.sh` setting `GGML_HEXAGON_DMA64=0 GGML_HEXAGON_NHMX=0`: control (SDK DSP library) and hybrid (open one).
    Neither has been installed.
  - Next: one short TEST-river song on build 45 with the DSP log (HMX lock?); then control vs hybrid, same short
    fixed-seed song. Both need the owner's go-ahead because "Use in app" replaces the in-progress inputs.
- **Twentieth round (2026-12-19): one project directory, outgoing-commit audit, development moved to `main`.**
  - Layout (owner's rule, now in AGENTS.md): everything project-specific is inside the project root, in git-ignored
    folders: `.worktrees/` (the `hexagon-open` worktree, moved with `git worktree move`), `.recovery/` (rollback kit,
    test APKs, session scratch, migration records with before-hashes) and `.local/` (the Linux build clone, the
    Hexagon SDK and JDK 21, the pinned LLVM main install plus an exact archive of its source and build trees, the
    released LLVM 23.1.6 Hexagon toolchain, research clones, the host-test weights). Every file was hashed before
    the move and checked after it; symlinks and directories compared; LLVM source+build archived (222,907
    entries, `tar --compare` clean). The release toolchain has 8 header pairs differing only in case (unused Linux
    netfilter headers); the folder cannot be case-sensitive, so those are kept in the original release archive
    (SHA-256 matches the release list). Originals removed only after verification. The moved compilers, JDK and
    SDK compiler run in place. Only general shared tools (Android SDK, Gradle cache) stay outside.
  - Audit of the unpushed `278d9c2` and `3ddfdac`: owner's identity, no trailers, binaries, credentials or SDK files.
    Found and fixed in this round's commit: NOTICE's QAIC licence text shortened the BSD-3-Clause-Clear disclaimer
    (now QAIC's LICENSE.txt verbatim, checked by machine); one handoff line named the development environment.
  - Published history: 22 of the 46 commits (15 Dec) are authored and committed as an AI assistant
    (`noreply` address), against the owner's global Git policy. How to handle them is the owner's decision; nothing
    is rewritten until then. AGENTS.md now enforces the policy: owner's identity only, identity checked (config
    scopes, includes, environment) before each authorized commit, outgoing metadata and messages checked before push.
  - Branches: local `main` fast-forwarded to `3ddfdac` (all hashes kept); development continues on `main`. The old
    public branch is not pushed to and not yet deleted; `origin/main` is still the initial commit. CI triggers on
    `main` only. `hexagon-open` (from `6d59191`) stays local with its commits and uncommitted work.
  - Tests: 118 pass, 0 failures (run from the moved build clone with the moved JDK).
- **Twenty-first round (2026-12-19): metadata-only history correction applied and published (owner-approved).**
  - Scope: only the AI-assistant author/committer identity on the 22 commits of 15 Dec became the owner's identity;
    every commit, tree, message, date and parent relation kept. git-filter-repo 2.47.0 (MIT) in an isolated mirror
    (`.recovery/history-rewrite/`: report, verify script, old-to-new map `commit-map-old-to-new.tsv`); the full
    original history is in `.recovery/history-backup/` (mirror, bundle, ref and commit lists, checksums).
  - Root `27173cd` excluded, so its GitHub signature and hash stay. Byte-level check of all 50 commits: 22 identity
    corrected, 27 re-parented only, 1 unchanged; trees identical 50/50; the 22 SSH signatures on the corrected commits
    are dropped (they signed the old identity). Old hashes cited in docs text and in one commit message stay as text.
  - Applied: local `main` `d7c82a9` -> `1b76aa5`, `hexagon-open` `00928c3` -> `96a3976` (soft moves, identical
    trees, uncommitted work in both checkouts unchanged; `hexagon-open` still branches from the dev history, now
    `61cc13b`). Outgoing audit before the push: 47 commits, owner's identity only, no trailers, AI names, `[apk]`,
    local paths or secrets in 509 file versions (the only key is the public dev key).
  - GitHub: `main` pushed normally `27173cd..1b76aa5` (fast-forward, one skipped Actions run); the old development
    branch deleted; the `dev-latest` prerelease (build #23, `3a15d21`) and its tag deleted after a private archive in
    `.recovery/dev-latest-archive/` (full release record, notes, both APK assets matching GitHub's SHA-256 digests,
    signer = dev key, tag commit bundle). GitHub now has only `main`; no tags, no releases. The 42 historical
    Actions runs remain (deleting them needs separate approval). No replacement APK until the licence clearance:
    the bookmarked dev-latest download link now returns 404.
  - The obsolete local development branch (`3ddfdac`) and the stale local tag `dev-latest` (`52423e4`) were deleted
    after confirming both are in the backup mirror, bundle and ref record. Local refs now: `main`, `hexagon-open`
    (local only), `list`. README and docs/TESTING.md say APK downloads are temporarily unavailable pending the
    licence clearance (the old link is gone).
- **Other YuE2 apps (read for ideas, no code taken):** YuE2 Studio has nothing for a singing outro beyond its tags. YuE2-ComfyUI
  (Apache-2.0) measured that one empty bar at the end of a score cuts singing past it from 5 of 18 to 7 of 64 songs,
  and redraws single sections with the model choosing the join: useful for section regeneration. The "min tokens"
  problem does not apply here (200 tokens, 8 s).
- **Outro label (owner's idea), 10 fresh songs each, no redraw, judged by the detector:** `[Interlude]` in lyrics and
  score 10 of 10 sing; lyrics only 9; `[Interlude]` + `[End]` 9; `[Instrumental Break]` + `% interlude` 7; `[Instrumental
  Break]` in both 6; `[Instrumental]` in both 5. `[Outro]`: 20 of 20 in the redraw test. With `[Instrumental]` and the
  redraw, 8 of 8 songs kept a clean outro and 4 needed no redraw, but one sang its lyrics far too fast and repeated. The app
  does not change the user's labels.
- **Scores (new, built, NOT run on the phone):**
  - "Score" on every song in My songs and "Show score (ABC)" after a job: view, copy, share, or put into section 2. Covers
    scores the model wrote (they were already saved as `song.abc`).
  - "Score from a recording…" in section 2, also offered for a saved song without a score: `RecordingDecoder` (MediaCodec
    to WAV, 10 minutes at most), then `nativeTranscribe` (yue2.cpp's SheetSage2 + MERT, CPU only). Two optional
    models, 1.0 GB, same pinned repository and CC BY-NC licence. Cancel ends the engine process. Scores are kept in
    `outputs/scores/`; there is no list of them in the app yet.
  - Host check on one generated 160 s song: key right, 123 instead of 121 bpm, 359 of 442 sung notes at the right beat and
    pitch (a semitone off, as a chance level: 106), accepted by `NativeAbc`. Repeated sections are not all named. Desktop
    CPU: 96 s, 4.9 GB peak. Phone time and memory are unknown.
- Host tests run about 20 times faster on an NVIDIA GPU: configure `tools/host-harness` with
  `-DGGML_CUDA=ON`.

**Earlier: the ending (Y-23). Works on the phone by measurement; waiting for the owner to listen.** After the last verse the model
plays part of the outro, then jumps back to the last chorus, replays the two verses after it, and
only then ends properly. The owner listened to the 190 s song: it sounds good, but that repeat is not in the song.
- With room to finish (360 s cap) the model ended by itself at 196.0 s, after one such repeat.
- The fix: `third_party/patches/yue2-end-push.patch` + `yue2_end_push` in `yue2_hooks.h` raise the
  end token's logit by 8 from the last sung note of the supplied ABC (at most 16 s before the score's end),
  and by 11 plus 2 per second from the score's end. `EndingPlan` (yue2-core) computes the two frames; off
  without an ABC, when the cap is not past the score's end, or when the app's "End the song with
  the score" box is unticked (`EngineOptions.endWithScore`, on by default). Log: an `[Ending] ending
  with the score` line and `end_start_frame` / `end_score_frame` in `engine.request`.
- Host test (`tools/host-harness/ending_probe.cpp`, real Q5_K_M weights, CPU): keep the owner's song's own tokens
  up to the outro at 146.8 s, draw the rest again with different seeds up to 172.6 s. Score end 162.64 s.

  | Change | Ended by itself |
  |---|---|
  | none | 0 of 14 (the model's own P(end) is mostly 1e-8 to 1e-5) |
  | no `[Outro]` tag in the lyrics | 0 of 4 |
  | `% outro` comment before the second half of the outro | 0 of 2 |
  | outro cut to 4 bars in the ABC | 1 of 4 |
  | +8, then +1 per second past the score's end | 5 of 5, at +0.4 to +7.5 s |
  | **+8, then +11 and +2 per second (what the app uses)** | **10 of 10, at 0.0 to +3.1 s** |

- Phone (local build of the same code as `ba312a0`, Q8_0, Sustained, one session, cap 190 s, USB
  charging): the model ended the song itself at **165.2 s** (score end 162.6 s), no fade needed. Total
  472.4 s; decode 55.7 ms/token; NAR 5.13 and 0.95 s/step; VAE 30.3 s; thermal light from 310 s,
  moderate from 388 s, battery 37.7 °C at the end. A chroma comparison finds no return to the last
  chorus: 152 to 164 s matches the outro's own music 8 s earlier. The level is still about -10 dB at 164.2 s and
  -18 dB in the last half second, so the last note may stop short.
- Open: nobody has heard it yet, and only one song was tested.

**Next actions, in order**
1. (Done: the owner confirmed the second song rendered in one piece, seventh round.) On the phone, when cool:
   Fix on a song with a model-written score (and see the eighth round for what is left on heat).
2. A queue that starts the next song when the phone is cool. (Keeping a cancelled song's work: done, ninth round; hearing only the part made so far is not.)
3. Y-26 (one and two sessions give different audio), Y-22
   (VAE ops on the CPU for long songs). Replace the 256 MB split working-space guess.
4. Later: regenerate only a section of a saved song (yue2.cpp's `source_tokens` continuation; every
   saved song keeps its tokens), BF16 backbone, OpenCL comparison, ADPF hints.

**Needs the owner:** distribution clearance for the Hexagon DSP libraries (Qualcomm SDK terms;
pending, does not block testing); a go-ahead for each further full-length song.

**Build:** JDK 21, Android SDK with NDK 30.0.16248370 and CMake 4.1.2, `HEXAGON_SDK_ROOT` at Hexagon
SDK 6.7.0.0 (Linux only; CI takes it from a pinned image), and `ninja` on the PATH (the SDK's CMake
folder has one), or the Hexagon sub-builds fail to configure. Then `./gradlew test
:app:assembleDebug`. Set `YUE2_BUILD_NUMBER` to at least the installed build's number, or Android
refuses the update as a downgrade. Check that the APK holds four `libggml-htp-v*.so`.

## Evidence: 360 s attempt and the song library (local builds, 15 Dec 2026)

- **360 s, Q8_0, Sustained, two sessions (Automatic), charging over USB:** split layer 13. LM
  1,046.5 / 833.3 MB, KV 728 / 840 MB, NAR 668.2 / 765.4 MB. LM matmuls 52 + 61 of 113 and NAR 55 + 61 of 116, none on
  the CPU. Decode 58.4 ms/token; end token at step 4,900 (196.0 s). Thermal light at 220 s, moderate
  at 362 s, **severe at 582 s** (40.5 °C): cancelled by rule at NAR step 29 of the first chunk. No
  audio. Started at 31 °C, about 20 minutes after the previous full song.
- **Song library:** `SongLibrary` (yue2-runtime) lists every folder under `files/outputs` that holds
  audio; `info.json` adds the title, length, model and whether the song ended itself; older songs
  get their length from their tokens. App section 5 "My songs": play/stop, use as base, save to
  Music, share, delete. Diagnostics is now section 6. Checked on the phone: list (older songs included), play,
  save to Music, delete, and use as base (inputs identical afterwards, by hash). `info.json` is
  written for new jobs. Share from the list has not been exercised.
- **Player bar** (`PlayerBar.kt`, bottom of the screen): position, seek, pause/resume and close checked on the phone.
- Tests: 90 pass (5 new for the library, 4 for `EndingPlan`). Uninstalling the app still removes the songs.

## State: milestone 4 (Hexagon NPU): build 21 short tests pass on the phone, one and two sessions; 190 s song done on one session, ending still not reached

- **Owner decision (15 Dec 2026):** "option 1": the public APK ships the Hexagon-built DSP
  libraries; distribution clearance is a separate row, still **pending** (ROADMAP, NOTICE).
- **Build:** `yue2-runtime/build.gradle.kts` passes `-DYUE2_HEXAGON_SDK` from env
  `HEXAGON_SDK_ROOT` (or Gradle property `yue2.hexagonSdk`). With it, CMakeLists turns on
  `GGML_HEXAGON` (with `PREBUILT_LIB_DIR=android_aarch64` and `HEXAGON_TOOLS_ROOT` read from
  `hexagon_sdk.json`), builds the `htp-v73/v75/v79/v81` ExternalProjects as dependencies of
  `libyue2engine.so`, and copies `libggml-htp-v*.so` next to it so AGP packages them. Without the
  SDK the build is CPU only, as before.
- **SDK source:** `/opt/hexagon/6.7.0.0` (SDK 6.7.0.1, Hexagon Tools 21.0.04) from
  `ghcr.io/snapdragon-toolchain/arm64-android:v0.8`, digest
  `sha256:e39e5e9c0957550a92c0de756b7556d81196c7c7f7328ed80de252bfb4878adf` (10.0 GB image).
  CI pulls it, copies only that folder out, deletes the image, and caches the folder
  (`actions/cache@v6`, key by digest). A CI step fails the build unless the four skels are in the APK.
- **Device choice:** `EngineOptions.device` (`ComputeDevice` AUTO / NPU / CPU) goes to the JNI.
  `select_device` lists the ggml devices, then for AUTO and NPU opens a trial HTP0 session
  (yue2.cpp's `backend_init` would `exit(1)` on a failing device). NPU fails the job at stage
  `device` with the reason. AUTO falls back to CPU with `[Engine] FALLBACK: ...`. The result JSON
  has `"device"`. The service sets `GGML_HEXAGON_LIBHTP_DIR` and `ADSP_LIBRARY_PATH` to
  `nativeLibraryDir`, and the app uses `jniLibs.useLegacyPackaging = true` so that folder holds
  real files. The runtime manifest declares `libcdsprpc.so` (optional) as a native library.
- **Placement report:** `yue2_placement.h` is appended to the build copy of `backend.h`. It wraps
  `backend_sched_new` (records the stage label from `backend_init`) and
  `ggml_backend_sched_alloc_graph`, and prints one line per stage and graph shape:
  `[Placement] LM: 1057 nodes, 1 splits; CPU=691; mul_mat CPU=183/183`. Core `EngineTimings`
  parses these (largest graph per stage), the summary shows matmul share off the CPU per stage,
  and the client logs `engine.placement`, `engine.fallback` and `engine.device` (including
  `ggml-hex:` lines).
- **UI:** Device spinner in section 4 (saved in prefs); the speed test uses it; the result says
  which device ran.

### M4 verified results (cloud container, not the phone)

- Source tests: 63 pass (core 52, runtime 11). New: placement parsing, fallback recording.
- Native build with the SDK: pass. APK (debug) contains `libyue2engine.so` 29.7 MB,
  `libggml-htp-v73.so` 1,884,104 B, `-v75` 1,888,520 B, `-v79` 1,876,424 B, `-v81` 1,900,680 B;
  native libraries stored compressed (legacy packaging).
- Host x86 run (CPU build, same JNI and patched sources, sample, 5 s, 4 steps, 2 threads, device
  auto): `device mode auto; devices: CPU`, then `FALLBACK: NPU unavailable (this build has no
  Hexagon NPU backend)`; placement lines `LM: 1057 nodes ... mul_mat CPU=183/183`,
  `NAR: 1163 nodes ... CPU=200/200`, `VAE: 495 nodes ... CPU=6/6`; result ok, `"device":"CPU"`,
  5.0 s of audio.
- CI run #11: SDK extracted from the image (3.3 GB, unpacked as root, then cached), Gradle build
  4 min 23 s, APK contains `libggml-htp-v73/v75/v79/v81.so` and `libyue2engine.so` (29.7 MB).
  Run #10 failed: `docker cp` could not create the read-only folders as the runner user.
- Not verified: anything on the DSP. No HTP session has been opened on a phone yet.

### Physical evidence: first NPU run (build 11, session 20261215-021043-c052)

NPU-only quick speed test (sample, 5 s, 8 steps, Q5_K_M, 8 CPU threads). HTP0 session opened on
cdsp (v81, DMA64, hwinfo: 10 threads, 8 HVX, 1 HMX, 8 MB VTCM), skel loaded by absolute path from
`nativeLibraryDir`, vmem 3,347,095,552, power mode burst. Result ok, `"device":"HTP0"`, the owner
played the audio.

| Stage | Placement | NPU (build 11) | CPU 8 threads (build 8) |
|---|---|---|---|
| LM load | 1,542.4 MB weights + 224 MB KV in HTP0 buffers | 2.5 s | n/a |
| LM prefill | 126/127 matmuls on HTP0 (1 on CPU) | 589 tokens/s | 47.8 tokens/s |
| LM decode | same | 29.2 ms/token | 61 ms/token |
| NAR | 144/144 matmuls, all 658 ops on HTP0 | 120 ms/step (first step 466 ms) | 5.6 s/step |
| VAE | 6/6 matmuls on HTP0; 91 ops on CPU (ADD, MUL, SIN, COL2IM_1D), 135 splits | 1.56 s | not split out |
| Total | | **11.2 s** | 67.1 s |

Engine peak RSS 1,238 MB (CPU run: 3,242 MB): the weights live in FastRPC shared buffers, which
RSS does not fully count, so RSS is not the memory footprint on the NPU path. Thermal "none".

### Physical evidence: owner's song on the NPU (build 11, same session, Q8_0)

Q8_0 backbone downloaded in the app (3,810,232,064 B, SHA-256 verified, 13.0 MB/s over 4
connections). Owner's song (3,731 prompt tokens), NPU only, 8 threads, 32 steps.

| Run | Total | Prefill | Decode | NAR | VAE | Thermal |
|---|---|---|---|---|---|---|
| 30 s (Q8_0) | **85.2 s** (CPU build 7, Q5: 3,982 s) | 2.0 s (1,839 tok/s) | 48.9 ms/token | 27.1 s: 693 frames 600 ms/step, 57 frames 248 ms/step | 9.2 s (2 tiles) | none, ends "light" |
| Full 167 s (Q8_0) | **503.7 s** (8.4 min; 3.02 s per audio second) | 1.9 s | 232.5 s for 4,175 tokens (55.7 ms/token) | 168.8 s: 2,229 frames 2.84 s/step, 1,946 frames 2.43 s/step | 90.1 s (9 tiles, CPU 4+ cores busy) | none → light → moderate (~90 s) → severe (~300 s); battery 31 → 42 °C while charging; CPU clocks down to 787–1,113 MHz |

Placement: LM 112/113 matmuls on HTP0 (one matmul on CPU every token), NAR 116/116, VAE 6/6 with
ADD/MUL/SIN/COL2IM_1D on CPU (135–153 splits). Owner reference: geode, fp16, 4 min of song in
14 min (3.5 s per audio second); different precision and length, not a like-for-like comparison.

Observations: (1) VAE is 18% of the full run and slows under heat because its non-matmul ops run
on the throttled CPU. (2) NAR steps drifted +10–17% within each chunk as heat rose. (3) Between NAR
chunks yue2.cpp reloads the LM for 4.4 s (load, prefix, unload). (4) Q8_0 LM 2,195 MB + KV 896 MB
= 3.09 GB of the 3.35 GB DSP window: a longer song at Q8_0 would not fit (Q5_K_M has ~0.65 GB
more room). (5) The phone was charging, which adds heat.

### Build 15 (`ef000a9`, CI run #15): NPU fixes

- `third_party/patches/ggml-hexagon-sin.patch` (ours, MIT): `HTP_OP_SIN` in ggml-hexagon (f32,
  `hvx_vec_sincos_f32`). CMake copies ggml to `<build>/ggml-patched`, applies the patch
  (`patch -p1 --forward --batch`, FATAL on failure; stamp = ggml rev + patch SHA-256s). The
  submodule stays clean. After changing ggml paths, delete `yue2-runtime/.cxx` (stale htp
  ExternalProject cache).
- NPU power mode: `EngineOptions.powerMode` (`NpuPowerMode` BURST / SUSTAINED / BALANCED, wire =
  ggml-hexagon names) → service sets `GGML_HEXAGON_POWER_MODE` before the job. App: "NPU power"
  spinner, heat dialog for songs > 90 s on Burst while charging (`generate.heat_warning`).
- Memory pre-flight: `NpuMemoryCheck` (window 3,192 MiB, margin 64 MB, LM size table by file
  bytes, KV doubled under guidance). Client refuses a job that does not fit at stage `preflight`
  with the longest fitting duration; `engine.preflight` log line.
- `[Placement] <stage>: CPU mul_mat ...` names each CPU matmul with `npu_supports` (only for
  mixed-backend graphs).

### Physical evidence: build 16 (owner, OnePlus 15)

- Speed test (Q5_K_M, NPU, Burst): 10.5 s total (build 11: 11.2 s); VAE 0.99 s (1.56 s); VAE
  77 splits, CPU ops ADDx14, COL2IM_1Dx6, MULx28 (SIN gone).
- Owner song, Q8_0, 167 s, Sustained, not charging: 535 s total; 69 ms/token; NAR 187 s; VAE
  45.5 s (build 11: 90 s); thermal moderate, 37.2 °C (build 11 on Burst while charging: severe,
  42 °C). Pre-flight estimate matched (KV 896 MB).
- The LM's CPU matmul was named: `lm_head.weight (view)` q8_0 [2048, 32769], `npu_supports=no`.
- Owner listening: no hiss. After the song the model repeats the last couple of sections and the
  audio stops abruptly; the result says `truncated: true` (4,175 frames = the 167 s cap; score
  nominal 162.6 s; "Use score length" then set nominal + 4 s).

### Physical evidence: build 21 (`a4c9e46`, CI run #21; session 20261215-203129-cc29, over adb)

APK from dev-latest (SHA-256 `58d2b44c…85c8`, dev-key signer `b5970d79…c93b`, four HTP libraries),
installed with `adb install -r`; the three models survived. Charging over USB, thermal status 0
throughout, battery 27.9 to 29.9 °C.

Quick speed test (built-in sample, 5 s, 8 steps, Q5_K_M, NPU only, Burst, 8 threads), three runs each,
in the order One, Two, One, Two, Two, One:

| Sessions | Total (s) | LM decode (ms/token) | NAR (ms/step) | VAE (ms) |
|---|---|---|---|---|
| One (HTP0) | 8.68 / 7.25 / 6.78 | 20.6 / 20.6 / 20.6 | 158 / 162 / 155 | 500 / 466 / 489 |
| Two (HTP0+HTP1) | 8.37 / 6.98 / 6.66 | 19.8 / 19.4 / 19.9 | 158 / 155 / 161 | 507 / 678 / 487 |

- Totals fall with run order because model loading gets faster (LM load 1.6 s → 0.35 s). One and Two
  are within run-to-run spread on this short test. Build 16 was 10.5 s.
- One: LM 127/127 and NAR 144/144 matmuls on HTP0, 1 split each (Y-21 fixed). VAE 13 splits
  (was 77), only COL2IM_1Dx6 on the CPU (Y-22 fixed).
- Two: HTP1 opened (virtual session 1, vmem 3,347,095,552), split layer 11. LM matmuls 50 HTP0 +
  77 HTP1, NAR 59 + 85, 2 splits each, none on the CPU. Buffers: LM 722.3 / 682.3 MB, KV 88 / 136 MB,
  NAR 410.3 / 626.4 MB.
- Each mode is repeatable (three identical MP3 hashes), but One and Two give different audio (Y-26).
- The LM's Q5_K_M buffer is 1,404.7 MB against the pre-flight's 1,300 (Y-27).
- Pre-flight, owner's song at Q8_0, Automatic: 167 s one session (2,841 of 3,192 MB); 300 s one
  session (3,177); 360 s two sessions (split 12, 1,620 / 1,718 MB + 256 each). Estimates only: no
  Q8_0 job has run on this build. "Use score length" gives 188 s.
- FLAC: 10 s excerpts of the owner's song (8 steps, Q5_K_M, One): flac16 894,738 B, flac24
  1,922,740 B; 48 kHz stereo, both decode cleanly in ffmpeg. Share opens the chooser (type
  `audio/flac` is from the code, not observed).
- `[Ending]` and the fade were logged on every run (all cut by the cap). A song that ends by itself
  has not been seen yet.
- No line of the owner's style, lyrics or ABC (98 lines of 16+ characters checked) is in the log.
- Nobody has listened to this audio.

Owner's song, 190 s, Q8_0, Sustained, one session (Automatic), 32 steps, charging over USB:

| Total | Prefill | Decode | NAR (s/step, two chunks) | VAE | Thermal |
|---|---|---|---|---|---|
| **582.3 s** (3.06 s per audio second) | 2.5 s | 58.2 ms/token (4,750) | 5.11, 2.77 | 34.4 s | 0 until 436 s, light from 451 s, moderate from 529 s to the end; battery 28.2 → 36.5 °C |

- LM 113/113 and NAR 116/116 matmuls on HTP0. The VAE logged two graph shapes: 13 splits (only
  COL2IM_1D on the CPU) and 77 splits (`ADDx14 COL2IM_1Dx6 MULx28` on the CPU), see Y-22.
- The song did **not** end by itself: cut at 190 s (`truncated`), last 3 s faded. (It needed 196 s, see the 360 s attempt.) A chroma comparison
  suggests about 156 to 180 s repeats 125 to 149 s; the owner heard the same.
- 188 s failed at once on build 21: `prefix 3731 + budget 4700 + end exceeds context 8192` (Y-28).
  Fixed; a local build with the fix got past that check at 188 s (max_seq 10,240, prompt prefilled)
  and was then cancelled on purpose. No full song has run with the fix.
- 360 s on two sessions was not run: the 190 s run reached thermal "moderate".

### Build 17+ (`592772d`, `6eb7fe2`, `8d7fc35`): design notes

- `yue2-lm-head-window.patch` (patch to the build copy of yue2.cpp `src/qwen3-lm.h`, ours, MIT):
  when the model does not write its own score (`cot` off, or ABC supplied), load only the 32,769
  music rows (151852..184621, MUSIC_END included) of `lm_head.weight` as a tensor of their own →
  the matmul can run on HTP0, and 243 MB (Q5_K_M) / ~315 MB (Q8_0) less weight. Host: identical
  tokens, bit-identical MP3. JNI sets `yue2_lm_head_window_*` (`yue2_hooks.h`) per job.
- `yue2-vae-row-split.patch` (`src/vae.h`): on NPU jobs only (`yue2_vae_row_split`), long snake
  and bias broadcasts are computed as [T/k, k, C] so they fit VTCM. CPU builds keep the fused
  form: host bit-identical.
- FLAC (`6eb7fe2`): `yue2-core/.../audio/Flac.kt`, our encoder written from RFC 9639 (fixed
  predictors 0–4, partitioned Rice, stereo decorrelation, CRC-8/16, MD5). `flac16`/`flac24` ask
  yue2.cpp for wav16/wav24; the engine service converts block by block (memory constant; host:
  180 s in 1.5 s, under a 64 MB heap), deletes the WAV, logs `[FLAC] ...` (`engine.flac`). Failure
  keeps the WAV and sets `flac_error`. Verified: round trip through a test decoder (CRC + MD5
  checked) and ffmpeg decodes 16- and 24-bit files bit-identically to the source WAV.
- Song ending: yue2.cpp's `duration` is a cap (upstream default 360 s); the model ends a song with
  MUSIC_END. Changes: "Use score length" = nominal + max(20 s, 15 %) (`SongPreflight
  .lengthCapForScore`; 162.6 s → 188 s); a cut song (`truncated`) gets a raised-cosine fade over
  min(3 s, length/4) in the JNI before writing (`yue2_ending.h`; `[Ending]` line, `faded_s` in
  the result); a song check finding `lyrics_ending` when the last lyrics section is not an
  outro/ending. Host: 5 s job → `faded_s` 1.25, tail −52 dBFS. Why the model repeats rather than
  ends is not established; the owner offered the MP3 (their choice; never commit it).
- Two NPU sessions (Y-25): `third_party/patches/yue2-two-sessions.patch` (qwen3-lm.h, nar.h,
  static-graph.h) + `yue2-runtime/src/main/cpp/yue2_split.h` (appended to the build's backend.h
  after yue2_placement.h). `yue2_split_layer` > 0: LM and NAR layers >= split, their KV layers,
  the LM head, final norms and `llm2vae` load on HTP1 (own WeightCtx / KV ctx+buffer); the
  embedding and the NAR input side stay on HTP0. Scheduler = [HTP0, HTP1, CPU]
  (`yue2_split_sched_new`); the LM static decode graph's direct single-backend path is disabled
  when the scheduler has > 2 backends. Adapters are refused under the split. Facts it relies on
  (ggml-hexagon source): `GGML_HEXAGON_DEVICES=2` reserves a second FastRPC session (own address
  space, own measured max_vmem); a session reading another's tensor maps that whole buffer
  (`clone_buffer`), which is why weights/KV must stay with their ops; virtual-session copies use
  `enqueue_cpy` on the destination.
  Kotlin: `EngineOptions.npuSessions` (`NpuSessions` AUTO/ONE/TWO); `NpuMemoryCheck.plan/split`
  pick one session if it fits (AUTO), else the most even split (embedding = full head, layer =
  (LM - 2 heads)/28, NAR layer = LM layer, KV per layer; 256 MB per session working space,
  unmeasured); client passes `split_layer` (bundle `KEY_SPLIT_LAYER`), service sets
  `GGML_HEXAGON_DEVICES` 2 or 1; JNI `nativeGenerate(..., splitLayer, listener)` fails at stage
  `device` if HTP1 is missing; result `device` = `HTP0+HTP1`. App: "NPU sessions" spinner; the
  speed test honours it. Host check (env `YUE2_TEST_SPLIT_DEVICE=CPU`, test hook only): split at 14
  → LM 771.2/527.8 MB, KV 112/112 MB, NAR 478.6/475.3 MB, MP3 bit-identical to unsplit.
- Tools (`tools/README.md`): `tools/host-harness/run.sh` is the desktop engine build used for
  every host check above (now in the repo, paths portable; re-verified from a clean build: same
  MP3 as before, split 14 bit-identical); `tools/ggufsize.py` gives per-part GGUF sizes.
- Owner's computer and phone: from now on a local agent session can drive the OnePlus 15
  over adb. Never uninstall the app or install an APK signed with another key than
  `keystore/dev-debug.jks` (the installed models would be lost); NPU tests need an APK built with
  the Hexagon SDK (CI dev-latest, or `HEXAGON_SDK_ROOT` set locally).

### Status rows (M4)

| Row | State |
|---|---|
| Source tests | pass (90, JDK 21) |
| Native build | pass (local, NDK 30 + Hexagon SDK 6.7.0.1, patched ggml + yue2 src patches) |
| APK build/signature | CI run #17 (`592772d`), #18 (`21f7fb5`), #19 (`8d7fc35`), #20 (`52423e4`), #21 (`a4c9e46`), #22 (`04da4a5`, second attempt) pass |
| Installed app | local build of `3a15d21` plus the player bar and the end push (Hexagon SDK, dev key) on OnePlus 15 |
| Physical inference on NPU | pass (build 16): speed test 10.5 s; owner song 167 s at Q8_0 in 535 s; listening: no hiss, ending repeats then cuts. Build 21: speed test passes on one session (6.8–8.7 s) and two (6.7–8.4 s), every LM/NAR matmul on the NPU; 190 s at Q8_0 in 582 s on one session. The owner listened to it: good sound, one unwanted repeat before the ending (Y-23). 360 s on two sessions: loaded and ran, cancelled at thermal severe |
| Resource acceptance | not met yet: Sustained keeps thermal at moderate on 167 s; 6 min at Q8_0/fp16 does not fit one DSP session |
| Distribution clearance (DSP libraries) | **pending** |
| Integration acceptance (LODNARB) | not started |

## Milestone 3 record (engine on CPU)

- **Branch:** the former development branch, now `main`. M3 commits: `c88fa88` (engine build, engine process,
  core engine/model code) and the app commit after it (model install, Generate UI).
- **Engine:** `third_party/yue2.cpp` is a git submodule pinned at `1c5453a75dc8a52176dcb4dba21e5398bdd5e142`
  (MIT, 14 Dec 2026). Its `ggml` submodule is at `9b044a1dabb929ba14444fab3fdff5ddebe067ee`. It is
  compiled unmodified: CPU backend only, Release `-O3`, `armv8.2-a+dotprod+fp16+i8mm`, static, no
  OpenMP, into `libyue2engine.so` (23.4 MB unstripped in the debug APK). It needs only liblog,
  libandroid, libm, libdl and libc.
- **JNI** (`yue2-runtime/src/main/cpp/yue2_engine_jni.cpp`): it captures stderr through a pipe and
  forwards it line by line, supports cancel, and returns result JSON. It writes `song.mp3|wav`,
  `song.abc` (the score) and `song.json` (upstream's replay request) under `files/outputs/<time>/`.
- **Process model:** `Yue2EngineService` runs in `:yue2engine` and talks over a Messenger.
  `Yue2EngineClient` logs every step: `engine.request` (sizes and hashes only), `engine.bind`,
  `engine.line` (redacted), `engine.stage`, `engine.problem`, `engine.result` and `engine.died`.
  The engine process ends itself after each job. `LabApp` does nothing in the engine process.
- **Models:** `ModelManifest` pins `Serveurperso/YuE2-GGUF` at revision
  `e630f2b8f6aedf8254c3186438633c1b5eeaf80a` (sizes and SHA-256 in the file; weights CC BY-NC 4.0).
  `ModelInstaller` downloads only when the user asks. It resumes with HTTP Range, verifies SHA-256
  before accepting a file, imports through SAF by size and hash, and invalidates a file if it
  changes. Hugging Face redirects downloads to `us.aws.cdn.hf.co`.
- **App:** section 3 Models (download, verify, delete, import, cancel, free space) and section 4
  Generate (backbone, duration, flow steps, mp3/wav16, score-length button, memory estimate,
  progress, cancel, play, share audio and score). A foreground keep-alive service (`dataSync`, or
  `mediaProcessing` on API 35+) plus a partial wake lock run while a job runs, and the screen is
  kept on while the app is visible.

### M3 verified results (cloud container)

| Check | Result |
|---|---|
| `./gradlew test` | 61 tests, 0 failures (build 8): yue2-core 50, yue2-runtime 11. The runtime tests include a local HTTP server checking Range resume, hash rejection, marker invalidation and import rejection |
| Native build (NDK 30, arm64) | `libyue2engine.so` builds, exports the 3 JNI symbols; `.cxx/Release` uses `-O3` and the i8mm march |
| APK | `:app:assembleDebug` OK; the merged manifest has `Yue2EngineService` with `process=":yue2engine"`; both native libraries are in `lib/arm64-v8a` |
| CI | run #5 (`c88fa88`) passed with submodules |
| Host engine run (x86-64 container, 4 cores, so yue2.cpp used 2 threads) | The same `yue2_engine_jni.cpp` was built for Linux with the JDK's JNI and called from a Java harness that used `yue2-core`'s `EngineRequest` (sample song, `cot=full` with ABC, 10 s, 8 steps, Q5_K_M + VAE F32, both SHA-256 verified against the manifest). Result `ok`: a 10.0 s, 48 kHz stereo MP3 (128 kbps), mean -14.1 dB; the spectrogram shows structured music, but nobody has listened to it. Timings: LM load 1.2 s, prefill 2.6 s, semantic 33 s (133 ms/token), NAR 4.9 s/step, VAE 10.8 s, 86 s in total. KV 224 MB at max_seq 2048. Peak RSS 3.27 GB (includes the JVM and mapped model pages). Cancel at 15 s stopped at AR step 88 with `{"ok":false,"stage":"cancelled"}`. Every line parsed to the expected stage. This was not run on Android. |
| On the phone | **Run 1 done** (build 7, see below): owner's own song, 30 s, 32 steps, Q5_K_M, CPU 4 threads: generated and played. |

### Physical evidence: first generation on the OnePlus 15 (build 7, session 20261214-230212-6cf1)

| Item | Result |
|---|---|
| Downloads | Q5_K_M: 2,622,936,832 bytes in 1,203 s (2.2 MB/s, one connection), SHA-256 verified in 2.0 s. VAE: 530 MB in 14.7 s (36 MB/s), verified in 0.34 s. Both were redirected to `us.aws.cdn.hf.co`. |
| Request | The owner's song (style 571, lyrics 2,088, ABC 3,715 chars), `cot=full` with its own ABC, 30 s, 32 steps, mp3, max_seq 5120 (KV 560 MB) |
| LM | Load 1.5 s. Prompt prefill: 3,731 tokens in 198 s (18.8 tokens/s). Semantic: 750 tokens at 204 ms/token |
| NAR | Chunk 1: 693 frames, 32 steps in 3,272 s (88 s per step, rising to 112 s). Chunk 2: 57 frames, 286 s (8.9 s per step). The LM was reloaded in between (3.1 s). Total 3,559 s = **89% of the run** |
| VAE | 2 tiles, 59.8 s |
| Total | **3,982 s (66 min) for 30.0 s of audio**; MP3 480,000 bytes, played. Result `ok`, `truncated: true`, `score_generated: false` |
| Diagnostics | Every stage was logged and parsed; no song text in the log |

Not measured in that run: memory use, thermal state, core clocks. Build 8 samples these every 30 s.

Owner's listening check (15 Dec 2026): the 30 s from their own lyrics and ABC followed **the proper
melody and chords**. This is the owner's own judgement, not a measurement; nobody else has
listened to the audio.

### Physical evidence: CPU thread comparison (build 8, session 20261215-011459-15b6)

Quick speed test: built-in sample, `cot=full` with ABC, 5 s, 8 steps, Q5_K_M, charging, screen on,
thermal status "none" throughout, battery 32.9 to 34.1 °C.

| Threads | Total | Prompt (268 tokens) | Token decode | NAR per step | VAE | Busy cores | Peak RSS |
|---|---|---|---|---|---|---|---|
| 4 (upstream default) | 112.7 s | 9.8 s (27.3/s) | 63 ms | 10.4 s | 7.6 s | 3.6 to 4.0 | 2,878 MB |
| 6 | 75.2 s | 7.0 s (38.5/s) | 50 ms | 6.6 s | 4.7 s | 5.2 to 6.0 | 2,882 MB |
| 8 | **67.1 s** | 5.6 s (47.8/s) | 61 ms | **5.6 s** | 4.3 s | 6.5 to 7.6 | 3,242 MB |

- 8 threads is fastest overall (1.68x faster than upstream's 4), because the NAR dominates.
  Token decode alone is best at 6 threads. The app default is now 8.
- Sampled clocks: the 6-core cluster ran at 2,227 to 2,361 MHz (max 3,628) and the 2-core
  cluster at 883 to 1,632 MHz (max 4,608), with thermal status "none". Under sustained all-core
  load the phone keeps clocks well below the peak. This is a power policy, not overheating.
- Estimate for the owner's 30 s run at 8 threads: about 40 min instead of 66. CPU alone will not
  get close to real time. That makes M4 (NPU/GPU) necessary.


## Milestone 1 record

- **Branch:** the former development branch, now `main` (at the time `main` was the untouched initial commit).
- **Work:** see the commit log on this branch; the milestone-1 commit is the first one after `27173cd`.
- **Target device:** OnePlus 15 (CPH2749), Android 16 / API 36, SM8850 (Snapdragon 8 Elite Gen 5),
  Adreno 840, Hexagon v81. Taken from the owner's LODNARB project reference, 14 Dec 2026. Not
  re-measured here.

### What exists

- `yue2-core`: Kotlin ports of upstream YuE2 `protocol.py` and `skills/yue2-music/scripts/abc_tools.py`
  (Apache-2.0; attribution in file headers and NOTICE). Lyrics checks, song preflight, a diagnostics
  model (step START/OK/FAIL events as JSON lines), and an original sample song.
- `yue2-runtime`: FastRPC capability probe (`dlopen libcdsprpc.so`, `remote_handle_control
  DSPRPC_GET_DSP_INFO` on CDSP: arch, unsigned PD, HVX, VTCM, HMX). It runs nothing on the DSP.
  Also a device report and a diagnostics store (`files/diagnostics/session-*.jsonl`, flushed per
  line; previous-session unfinished-step detection; crash handler; zip/clipboard/Downloads export).
- Identity (owner decision, 15 Dec 2026): application id `com.postcog.yue2`; Kotlin packages
  `com.postcog.yue2.core`, `com.postcog.yue2.runtime`, `com.postcog.yue2.lab`. The first APK the
  owner installed (build 0, `io.github.lodlock.yue2.lab`) is a different app and can be uninstalled.
- `app` (YuE2 Lab): device check, song input (style, lyrics, ABC, mode, seed), check song, strip
  chords, prompt preview, file open, diagnostics export.
- CI: `.github/workflows/android.yml` builds, runs tests, uploads artifacts and publishes the
  `dev-latest` pre-release (`yue2-lab.apk`).

### Verified results (cloud container, not the phone)

| Check | Result |
|---|---|
| `./gradlew test` | 42 tests, 0 failures: yue2-core 38 (including upstream parity over 450 fixtures, 177 valid, with identical verdicts, error texts, reports and chord-stripped output), yue2-runtime 4 |
| Native build | `libyue2probe.so` arm64-v8a, exports both JNI symbols, needs only libdl/liblog/libm/libc |
| APK | `:app:assembleDebug` OK; minSdk 28, targetSdk 36; `uses-native-library libcdsprpc.so` present; signed with the dev key |
| Upstream accepts the sample ABC | yes (upstream `abc_tools.parse`: 8 bars, 240/11 s) |
| CI on GitHub | run #2 (`f2e0589`): all steps passed; `dev-latest` pre-release holds `yue2-lab.apk` (7,023,715 bytes, `com.postcog.yue2`, versionCode 3, dev-key signature SHA-256 `b5970d79…c93b`), checked by downloading the asset through the API. Run #1 (`eb79a21`) was cancelled by the next push. |
| On the phone | Build 2 (`f2e0589`) installed and run by the owner on the OnePlus 15, session `20261214-212236-772e`; log pasted into the chat. See "Physical evidence" below. |

Nothing here shows NPU execution: the probe only reads capabilities.

### Physical evidence: OnePlus 15, build 2, 14 Dec 2026

The owner ran this on the phone. The values are FastRPC capability answers, not proof that
anything executed on the NPU.

| Item | Reported |
|---|---|
| SoC | `SM8850` (QTI), board `canoe`, soc_id 660, Android 16 / API 36, kernel 6.12.58 |
| CPU | 8 cores, max 6 x 3628 MHz + 2 x 4608 MHz |
| RAM | 15,111 MB total, **3,794 MB available at probe time**; memoryClass 256 / large 512 MB (Java heap only) |
| GPU | Vulkan 1.4.0; `libOpenCL.so` present |
| FastRPC | `libcdsprpc.so` loads from the app (declared via `uses-native-library`) |
| CDSP answers (rc 0 for all) | ARCH_VER `0x8081` (v81), UNSIGNED_PD 1, HVX_128B 8, VTCM page 8 MiB x 1, DOMAIN_SUPPORT **0**, HMX depth/spatial **0**, async FastRPC 0 |
| Song preflight | The owner's own song (native ABC with Vocal + Ins melodies and chords, about 163 s, `cot=full`) passed with no errors. Only the content-free summary is in the log. |

Corrections made after this evidence (Y-5):
- DOMAIN_SUPPORT = 0 does not mean "no cDSP", because the domain answers every other query.
- HMX = 0 means "not reported", not absent.
- Empty [Intro]/[Interlude]/[Outro] sections are informational, not warnings.

### Toolchain

JDK 21.0.13 (container) / Temurin 21 (CI); Gradle 9.9.4 (wrapper); AGP 9.5.3 (built-in Kotlin);
Kotlin 2.4.21; Android platform 36 (+36.1 installed), build-tools 36.0.0/36.1.0, NDK 30.0.16248370,
CMake 4.1.2; androidx.core 1.17.0; org.json 20261213 (tests only).

### Workspace note

Outside the repository the cloud session used these paths, all of them container-local and
temporary: the Android SDK at `/opt/android-sdk`, the Gradle cache in `~/.gradle`, and a scratch
directory for upstream reference clones (YuE, geode for reading only, GenieX, quic/fastrpc,
yue2.cpp, llama.cpp docs) and the fixture generator script. Nothing was written to the Vesta repository.
