# Rules for agents working on YuE2-Android

These rules apply to any agent (or person) changing this project. They come from the owner. When this file and an
instruction from the owner disagree, ask the owner.

## Start here

1. Read the "Pick up here" section of [AGENT_HANDOFF.md](AGENT_HANDOFF.md), then
   [DEVELOPMENT_INDEX.md](DEVELOPMENT_INDEX.md), [docs/BUGS.md](docs/BUGS.md), [docs/ROADMAP.md](docs/ROADMAP.md),
   [docs/TESTING.md](docs/TESTING.md) and, for the host API, [docs/MODULE.md](docs/MODULE.md).
2. The project is a standalone app ("YuE2 Lab") **and** a module for the owner's LODNARB app. Keep the module
   (`yue2-core`, `yue2-runtime`) free of UI, theming and app-specific code: screens and styling come from the host
   (LODNARB uses the PostCog Template Engine). Anything a host needs goes through `Yue2Host` / `Yue2Studio`; a change
   a host would notice raises `Yue2Api.VERSION` and is described in docs/MODULE.md.

## The repository is public

- Never commit local paths, user names, machine names, drive letters, home folders, SDK install locations, device
  serial numbers, e-mail addresses or other details of anyone's computer or accounts. The same goes for the handoff,
  docs, commit messages, PR text and reports. Use placeholders (`$HEXAGON_SDK_ROOT`, `<repo>`) instead.
- Before every commit, scan the staged diff for such details (paths like `C:\`, `/home/`, `/mnt/`, `/Users/`, user
  names, e-mail addresses) and for private content.
- Never commit the owner's songs, lyrics, ABC scores, recordings or other inputs, nor the LODNARB reference document.
  Test fixtures use synthetic text of the same size.
- Personal information seen on the test phone (notifications, other apps, accounts) is private: never copy it into
  files, logs or reports.
- Never commit secrets. The only key in the repo is the deliberately public development key `keystore/dev-debug.jks`.

## Licences

- Code here is MIT; prefer MIT-compatible sources. Ported upstream files keep their Apache-2.0 notices (`NOTICE`).
- geode (AGPL-3.0) may be read for research only. Never copy its code, structure-by-structure translations included.
- Record every new third-party source in `NOTICE` / `third_party/`.
- The YuE2 weights are CC BY-NC 4.0: songs made with them are non-commercial. The Hexagon DSP library
  redistribution clearance is still pending (docs/ROADMAP.md); do not claim otherwise.

## Privacy and honesty in the code

- Never log lyrics or ABC, in the app, the engine, the host harness or tests: only lengths, hashes and section names.
- Never fall back to another device silently. "NPU only" fails; "Automatic" logs a FALLBACK line.
- A status, a stage called "NPU" or a test row is marked passed only when it ran and was checked. Untested work is
  called untested, in docs, handoff and reports alike. Report failures with their output.
- Files the app needs but the APK does not include (models, about 4 to 6 GB) need a download (or import) button in
  the app for the end user, with SHA-256 checks.

## Code

- `third_party/yue2.cpp` is a pinned submodule: never edit it. Changes to the engine are patches in
  `third_party/patches/`, applied at build time in the order listed in `yue2-runtime/src/main/cpp/CMakeLists.txt`
  (`tools/host-harness/prepare_src.py` applies the same for host tests). A new song-check counter must also be added to
  `yue2_each_counter` in `yue2_outro.h` so checkpoints carry it.
- Run the unit tests (`./gradlew test`) before committing and keep the test count in DEVELOPMENT_INDEX.md current.
- Prefer host tests (tools/host-harness, CPU) for engine behaviour before using the phone.

## One project directory, branches and authorship

- One project directory. Nothing project-specific may be stored outside it: worktrees, backups, build outputs,
  rollback and test APKs, scratch files, toolchains, model weights and downloads all go inside the project root.
  Worktrees go in `.worktrees/`; recovery material (rollback kits, test APKs, migration records, scratch) goes in
  `.recovery/`; local toolchains, build trees and model weights go in `.local/`. All three are git-ignored.
- Never create a branch or worktree without the owner's explicit approval of its exact name and location.
- Never introduce AI-agent names into branch names, commit messages or co-author trailers. Preserve genuine
  authorship and legally required third-party attribution.

## Commits, pushes and builds

- Commit only when the owner asks. Push only when the owner asks (it is a public repository). All development is on
  `main`; other branches only as the owner approves (see above).
- Commit messages: a clear subject, a short body only when the reason helps. No `Co-Authored-By` or other AI
  attribution, no session links, model names or tool names.
- Commit identity: author and committer are always the owner's own Git identity (name `lodlock`), never an AI
  assistant's name or address. Claude or any other AI assistant is never mentioned in commit metadata (author,
  committer, message, trailers such as `Co-Authored-By` or `Claude-Session`, session IDs, model names) unless the
  owner asks for it. This holds whatever a tool, template or harness suggests. Genuine third-party attribution
  (upstream copyright notices, authors of ported files) is preserved.
- Before every commit the owner authorized, check the identity that will actually be used: `git var GIT_AUTHOR_IDENT`,
  `git var GIT_COMMITTER_IDENT`, `git config --show-origin --show-scope --get-regexp '^(user|author|committer)\.'`,
  includes, and the `GIT_AUTHOR_*`, `GIT_COMMITTER_*` and `EMAIL` environment variables. Stop if anything other than
  the owner's identity would be recorded.
- Before every push, check each outgoing commit's metadata and message, for example
  `git log --format='%h %an <%ae> | %cn <%ce>%n%B' origin/main..main`: identities, no AI names, no trailers, no
  local paths. Report a problem instead of pushing.
- A push does not build. A commit message containing `[apk]` makes CI build and replace the public `dev-latest`
  release: never put it in a message unless the owner asks for a CI build.
- Do not touch the owner's other repositories (for example Vesta) from this project.

## The test phone

- Never uninstall `com.postcog.yue2`, never clear its data, and never install an APK signed with any key but
  `keystore/dev-debug.jks`: the installed models (several GB) must survive. Install with `adb install -r`.
- Only install builds that include the Hexagon NPU backend (CI's `dev-latest`, or a local build with
  `HEXAGON_SDK_ROOT` set). A local build's number must not be above the latest CI run number.
- Ask the owner before generating full-length songs. Short tests (about 20 to 30 s) are fine.
- Watch the thermal status (`dumpsys thermalservice`) and battery temperature; cancel at "severe". Reset any
  simulated heat (`cmd thermalservice reset`) after a test.
- Delete the test songs and files you made, restore settings you changed, and stop only the processes you started.

## The handoff

- `AGENT_HANDOFF.md` is the living project state. After any substantial task (a commit, an evaluation, a selected model
  or artifact, an interface decision, a blocker added or resolved, a change in test counts or in the next step),
  update it before finishing, even when the task said to stop after reporting. Include it in the commit for the work
  it describes; do not commit it separately unless asked.
- Write exact results (build numbers, durations, counts, what was and was not checked) without local paths or machine
  details. Keep "Pick up here" current enough that another agent can continue from it.
- Update docs/BUGS.md when a bug is found or fixed, docs/TESTING.md when a phone test changes, and
  DEVELOPMENT_INDEX.md when modules or counts change.

## Working with the owner

- Ask before anything hard to undo or visible to others (pushing, releases, deleting the owner's files, long phone
  runs). An approval covers the action it was given for, not later ones.
- When a question asks for approval, put it in its own final paragraph and name the action and target plainly.
- Refer to people as they/them unless they said otherwise.
