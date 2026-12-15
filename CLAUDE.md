# CLAUDE.md: Minecraft world hand-off ("Play" button)

## What this project is
Two players share one **modded Minecraft Java 26.3 / Fabric** world, with **no always-on server and no cloud host**. The world lives in a **private GitHub repo**. Whoever wants to play presses **Play**, and the tool then does the following:
- decides whether to host or join;
- takes a lock so the two of them never host at the same time;
- runs the dedicated server and opens Minecraft (Prism Launcher);
- when everyone leaves, saves and uploads the world and shows **"Safe to leave"**.

This folder is the **tool repo**: Java source, docs and launchers. The world itself lives in a separate repo, which only the tool writes to.

## Hard constraints (do not design around these without asking the user)
- **Host A is the user's Windows desktop** in a condo. Pulling the room key card cuts all power instantly, router included, so it can never be always-on and there's no Wake-on-LAN.
- **Host B is the friend's Apple Silicon MacBook Pro.** They mostly play alone while A is off. Everything must work on **Windows and macOS**.
- **Host C / dev machine:** the user's laptop (Windows, Wi-Fi, battery). It's also a real host (D-019): the user may host here and play on the desktop. **Since 2026-12-15 (D-034) this is a new laptop**, an ASUS Vivobook 15 (Windows 11 Home Single Language, Wi-Fi only, battery, 16 GB). It replaced the old Lenovo, which is being returned, under the same name `Laptop`, with its own `machine_id` and SSH key. JDK 25 is at `C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot`. Here `java` on PATH happens to be that Temurin 25 (Oracle Java 8's `java8path` comes after it), but **still never rely on `java` from PATH**: always use the JDK's full path. **Play runs from a separate copy, `C:\mc-handoff`**, which `Play.cmd` updates with `git pull --ff-only` on each start; dev work happens in this folder. So building or testing here doesn't change what Play runs. **Pushing to `mc-handoff` main does**, on all three computers at their next Play.
- **Minecraft 26.3 needs Java 25.** The 26.x world layout changed (`dimensions/minecraft/...`, `players/data/`), so treat the world folder as a black box.
- **The user decided:**
  - GitHub for storage (not Syncthing);
  - the tool is Java 25 with a Swing window and zero external dependencies;
  - Tailscale, with the friend invited and restricted by grants to `tcp:25565`;
  - SSH keys for GitHub;
  - **the user creates the GitHub repos**.
- **Ask before** installing software, creating SSH keys, pushing to GitHub, or committing.

## Read first, every session
1. `docs/STATUS.md`: where we are, next steps, open questions. **Update it before ending a session.**
2. `docs/DECISIONS.md`: why things are the way they are. Add an entry for any new decision.
3. `docs/DESIGN.md`: the spec. It covers the lock protocol, the Play state machine, recovery, and the failure matrix. Code must match it; if you change behaviour, change the doc in the same session.

## Layout
```
docs/                DESIGN.md, DECISIONS.md, STATUS.md
config/              shared.properties (world repo URL + shared defaults)
tool/src/handoff/    Java sources (package handoff.*)
tool/test/handoff/   tests + FakeServer (no JUnit; own tiny runner)
tool/build.ps1|.sh   build / test scripts (javac + jar, no Gradle/Maven)
launchers/           windows/Play.cmd, macos/Play.app
world-template/      files used by `init-world` to seed a new world repo
dist/                built jar (mc-handoff.jar)
```

## Build and test
- Windows: `powershell -ExecutionPolicy Bypass -File tool\build.ps1 test`
- macOS: `tool/build.sh test`

`build` compiles the jar to `dist/mc-handoff.jar`. `test` also runs the full test suite, which uses local bare git repos as a fake GitHub and a FakeServer in place of Minecraft.

## Code conventions
- **Java 25 only. No external libraries.** The tool includes a small JSON reader and an RCON client.
- **All git operations on the world repo go through a single serialized queue.** Two concurrent pushes would invalidate each other's lease.
- **Every write to the world repo is a lease (CAS) push** with an explicit expected sha, using a **fresh commit**. Never plain `--force`, and never re-push a commit that `main` already pointed to.
- **Record in-flight shas in the journal before pushing** (session pushes; `add-player`, `restore` and the history trim are idempotent and journal-free, D-020, D-030, D-032). After any failure, decide the outcome only from `git ls-remote`.
- **Never hand-edit the world repo** (not even with git plumbing). Change it only through the tool; to add a player, use `add-player`; to go back to an earlier version, use `restore`.
- **Files the tool writes use `\n` and UTC timestamps.** Journal writes are fsynced (force, then atomic move).
- **User-facing messages are plain language.** The friend isn't technical about git.
- **Commit hygiene:** mark the macOS launcher executable when committing (`git add --chmod=+x launchers/macos/Play.app/Contents/MacOS/play`).
