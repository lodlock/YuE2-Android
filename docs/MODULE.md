# Using YuE2 as a module

YuE2-Android is a standalone app ("YuE2 Lab") and also a module for other Android apps, LODNARB first. The app is
the module's first host: it uses the same API a host would, and adds only its screens and its notification.

Theming and screens are the host's: the module has no UI. (LODNARB's screens will come from the PostCog Template
Engine; YuE2 Lab's plain screens are for testing.)

## What a host depends on

`yue2-runtime` (Android library, brings `yue2-core`). It holds the native engine (yue2.cpp with the Hexagon NPU
backend, built when `HEXAGON_SDK_ROOT` is set) and runs it in its own `:yue2engine` process, so the engine's memory
is freed when a job ends and a crash there does not end the host.

The host's manifest gets the engine service from the library's manifest. The models are not in the APK (about
4 to 6 GB): the module downloads them (SHA-256 checked, resumable) or imports them, and the host must offer a
button for that.

## API (package `com.postcog.yue2.runtime.studio`, version `Yue2Api.VERSION`)

| Part | What it does |
|---|---|
| `Yue2Host` (the host implements it) | `storageDir`: private folder for `models/` and `outputs/`. `keepAlive(active, status)`: keep the process alive while the module works in the background (a foreground service showing `status`). `admit(kind)`: hold a job back, for example while the host's own model uses the NPU. |
| `Yue2Studio(context, diagnostics, host)` | Create one, for the process's lifetime (in `Application.onCreate`). |
| Models | `installer` (installed, file, verify state), `download(asset)`, `import(uri)`, `verify(asset)`, `cancelTransfer()`, `delete(asset)`. Assets: `ModelManifest`. |
| Songs | `generate(request, options, backbone, vae)` starts now (returns why not, or null). `enqueue(...)` waits until nothing runs, the phone is cool and `admit` says yes. `pauseGeneration()`, `resume(id, heat)`, `cancelGeneration()`. |
| Queue | `removeQueued(id)`, `holdQueue(hold)`, `checkQueue(now = id)` starts one now. |
| Score from a recording | `transcribe(uri, cpuThreads)`. |
| Library | `library`: finished songs (`list`, `title`, `retag` for the name and tags, `delete`, inputs back with `base` or `baseFromRecipe`; `SongDetails` for a details view), unfinished and queued songs. |
| State | `snapshot()` gives everything as plain data at once; `listen(l)` is called on the main thread when it changes; `statusLine()` is one line. |

Requests: `SongRequest` (style, lyrics, ABC or none, CoT mode) and `EngineOptions` (length, steps, device, NPU
sessions, heat mode). `SongPreflight` checks a request before it starts; `NpuMemoryCheck` says whether it fits the
NPU's memory.

## Rules a host keeps

- Lyrics and ABC are the user's: the module logs only their lengths, hashes and section names, and a host must not
  log more.
- The device choice is never changed silently: "NPU only" fails instead of falling back to the CPU.
- Songs made with the YuE2 weights are for non-commercial use (CC BY-NC 4.0).
- One song at a time: the NPU and memory are not shared between two jobs. A host that runs its own NPU model says so
  through `admit`.

## Not yet

- A React Native (Expo) bridge for LODNARB: a thin module that maps `snapshot()` to JS and the calls above to
  promises. It needs LODNARB's module setup, so it is built there.
- A published AAR: today a host builds `yue2-runtime` from source (it needs the NDK and, for the NPU, the Hexagon SDK).
