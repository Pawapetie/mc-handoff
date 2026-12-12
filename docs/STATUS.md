# Status

_Last updated: 2026-12-12, session 4. Next: server manageability (console + settings), see "Start here"._

**Session 4 in short:** the user added real server mods themselves, through the Server mods folder on the **real world** (laptop hosting, desktop playing), and played. Checked by Claude from the laptop's real data folder, everything is healthy:
- **Real mods check: passed.** Laptop session 14:27 added FerriteCore. Session `f0834dc` (16:53–17:07 local) added 11 more: Fabric API 0.169.0, Lithium, C2ME (alpha), ScalableLux (alpha), Krypton, ServerCore, TT20, VTPS, Cloth Config, ZConfig, Fast Noise.
  - The server loaded 88 mods (bundled modules included) and was ready 12 s after Play.
  - `payTVgamer` joined from the desktop and played about 11 min. Stop & save was CLEAN, and SAVING and the publish were APPLIED.
  - `pack/mods` = `server-mods` = `server-mods.synced` (12 jars, 10.6 MB). The mods' `server/config/` files are published too (c2me, lithium, servercore, tt20, zfastnoise).
- **Lock FREE seq 46; local = remote `f0834dc`;** working tree clean; nothing running.
- **Chunks are still vanilla zlib**, so the world stays readable without C2ME.
- **World:** 3,418 overworld chunks; no Nether or End yet. The tracked world tree is 20 MB.
- **Player:** 27.5 min played, no deaths, food 6/20, empty inventory. The items (30 oak logs, wooden sword and axe) are in a chest at (550, 71, 377) beside the crafting table.
- **Bug fixed (pushed with the user's OK):** `ModPlan.BUILT_IN` lacked `mixinextras`. Fabric Loader ≥0.15 provides it, so Lithium got a false "needs mixinextras … or the server won't start" warning. It's now built in, and `ModsTests` covers it (57 passed).
- **The user's next goal:** server manageability. "Right now there is no console or config file in which I can interact with the server at all, which is extremely crucial."

**Session 3 in short:** the user asked for drag-and-drop mod management in the Play window (no commands, no client sync) and approved each piece: the full-list Server mods folder, the start screen, stopping the Prism copy, and dropping jars onto the window. All of it was built, tested (57 passed) and pushed as `db7ff0a`. The user ended the session there; this end-of-session update was committed and pushed with their OK.

## ▶ Start here next session
**Session 3 (2026-12-12) built the Server mods folder (D-023) and the start screen (D-024).** The user's session-3 goal was "improving the system, make it more easily manageable, mostly in terms of installing mods and editing the server settings". Mods are done in code; settings are next.

1. **Ask first:**
   - about **step 6** (the friend's Mac): asked twice in session 3, not answered yet;
   - **which server mods** the user wants, for the real check below (Fabric API is the usual first one).
2. **What was built in session 3** (all tested with fakes, **not yet with a real Fabric server or real mods**):
   - The Play window opens on a **start screen** with **Play** and **Server mods**, plus a line saying how many mod changes are waiting. After a run it offers **Play again** and **Close**. Unfinished sessions now resume when Play is pressed, not when the window opens.
   - **Server mods folder** `~/MinecraftHandoff/server-mods/`: the full server mod list. Drag in to add, drop a new version to update (same mod id replaces the old file), delete to remove. Jars dropped onto the window are copied there.
   - On **Host**, Play syncs the folder (three-way, `state/server-mods.synced`), checks the changes, and asks **[Apply and play] [Play without them] [Cancel]**:
     - refused outright: not a mod, Forge/Quilt, client-only, over 95 MB, two versions of one mod;
     - warnings only: wrong Minecraft / Fabric Loader version, missing required mod, unreadable mod info, and removals ("deletes its blocks").
   - Confirmed changes go into `pack/mods` after the lock is taken and reach GitHub only with the final publish. If the server doesn't start, the world is released unchanged and the changes stay pending. Joining never applies changes.
   - **Play no longer copies mods into Prism** (the user's call): client mods are each player's own business. `client_exclude` is ignored.
   - Tool version **0.2.0**. Tests: **57**, see "Where we are".
3. **Next steps for mods:**
   - **Real check** on this laptop with the **test data folder** (`-Dhandoff.dataDir=C:\Users\mands\MinecraftHandoff-test`, world `mc-world-test`), never the real one:
     - drop **Fabric API** for 26.3 (and maybe one simple server-side mod) into its `server-mods`, press Play, apply;
     - check that the real Fabric server starts with them, that Modrinth joins, that the session publishes them, and that a second Play is quiet;
     - then try a deliberately wrong jar (a 1.21 mod) to see the real "didn't start" message.
     - That needs Modrinth downloads, so ask the user which mods they actually want.
   - Then do the same on the real world when the user is ready.
   - Not built: downloading from Modrinth by name, telling exactly which mods players need on their side, Minecraft/Fabric version upgrades.
4. **Server settings (the other session-3 goal), not started.** The earlier idea (`settings show` / `settings set` commands) predates the user's "no commands, drag and drop" preference. **Ask how they'd like to edit settings** before designing. Ideas to offer:
   - a **Server settings** button on the start screen that opens a small form (difficulty, game mode, view distance, PvP, max players, MOTD), applied like mods: only when hosting, confirmed, kept with the session's publish;
   - or an editable `server-settings.properties` file next to the mods folder, synced the same three-way way.
   - Either way, keep refusing the pinned keys (`online-mode`, whitelist, RCON, port: D-018) and validate values.
5. **Still open from session 2:**
   - step 7, laptop hosting chores: firewall tightening, lid setting, `tag:mc-host`;
   - the desktop's RAM, and whether a Windows Firewall prompt appeared there;
   - whether to add `pawapetie` to the real world.
6. Session 3's work (code, docs, `dist/mc-handoff.jar`) was committed to `main` and pushed with the user's OK (2026-12-12). Every Play launcher picks it up on its next `git pull`, so the desktop gets the start screen the next time Play opens.

**Launchers (user decision, 2026-12-12):**
- **The user** launches with the **Modrinth App**, not TLauncher or Prism. Play can't start Modrinth, so it hosts and shows the address, and the user opens Modrinth and joins `localhost`. Once mods exist, a `client_mods_dir` setting should copy `pack/mods` into the Modrinth profile's `mods` folder. Check Modrinth's real folder layout before building that.
- **The friend** launches with **Prism** (already supported: `--launch <instance> --server`), signed in with an **Xbox Game Pass Microsoft account**. That's a real Java licence only on **PC Game Pass / Game Pass Ultimate**, not console-only Game Pass, and it lasts only while subscribed. That satisfies D-018. Their Java username is still unknown.

**The user's Java account is `payTVgamer`** (UUID `a7a288c1-b779-4949-926c-9a97af0e34d7`). `pawapetie` is also on the list and is a real account (`8b8a384e-…`); ask whether to keep it.

**Answer the user gave to "testing or ready?":** still testing. It's a working prototype, not yet for everyday use.

## Where we are
- **Code:** PoC complete, plus `add-player`, the damaged-world guard and the same-world check (2026-12-12), plus the **Server mods folder and start screen** (session 3, D-023/D-024). `tool\build.ps1 test` → **57 passed, 0 failed** (2026-12-12, session 3).
- **Real runs on this laptop**, against `mc-world-test` with a real Fabric 26.3 server (2026-12-12):
  1. **Session 1** (init + first host): reserved in 6 s, the server ready in 22 s including the first-run download, auto-stopped (3-min test grace), saved, uploaded and released. A fresh world is 2.2 MB, and the upload was 0.22 MB compressed.
  2. **Session 2:** started through the real `Play.cmd` launcher. The desktop couldn't connect (it wasn't on the tailnet yet). The user stopped it with Stop & save: clean publish.
  3. **Session 3:** the desktop reached the server over Tailscale, but the server answered `Failed to verify username!`. TLauncher was using an offline profile, not the Microsoft account. The user stopped it with Stop & save: clean publish.
  4. **Session 4 (04:21–04:28 UTC), the first real join ✅:**
     - Play went from decide HOST to acquire to server ready in 9 s. Then `whitelist add payTVgamer` ran from `pack.properties`.
     - `payTVgamer` joined from the desktop (`100.73.22.9`, online-mode authenticated), played for 21 s and left.
     - Auto-stop came 5 min 22 s after they left (5-min grace plus the 30-s poll). The stop was CLEAN, and SAVING and the publish were APPLIED (8 s).
     - **Commit `23c3150`** (local = remote, working tree clean, lock FREE seq 41) contains:
       - the four overworld region files, which grew from 0.5 MB to 3 MB each (chunks generated around spawn);
       - new `entities/` and `poi/` regions;
       - `players/data/<uuid>.dat`, stats and advancements;
       - `whitelist.json` with both names.
     - **Upload:** 5.5 MiB compressed, with a 12.1 MB world tree. The whole `mc-world-test` history is now 13.2 MiB.
     - The `Prism not configured` warning is expected on the laptop.
- **Manual change to `mc-world-test`, and an incident (2026-12-12 ~04:18 UTC):**
  - Claude added `payTVgamer` to `players=` by hand.
  - The first commit (`99c7f27`) came from a `--no-checkout` clone with an empty index, so it **deleted every file except `pack.properties`**. It was live on GitHub for about 2 min.
  - It was fixed with fresh commit `881d515`: the `c82d765` tree plus the one-line change, sent as a lease push expecting `99c7f27`, and checked against `c82d765`.
  - The laptop's clone never fetched the broken tip.
  - **Lesson:** don't hand-edit the world repo; build `add-player` (step 3).
- The user's earlier template edit (`online-mode=false`) was reverted at their request on 2026-12-12; the template now defaults to `difficulty=hard`.
- **This end-of-session STATUS.md update may not be committed yet:** check `git status` and ask the user before committing.

## Environment (as of 2026-12-12)
- **Laptop** (dev machine and current test host, and a **real host** from now on, D-019; 13.7 GB RAM, Ryzen 5 6600HS, battery):
  - Tailscale name **babel**, `100.83.7.41`, logged in as `pawapetie@…`. Its Wi-Fi LAN IP is `192.168.1.101` (profile Public).
  - JDK: `C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot`.
  - **Real** data folder `C:\Users\mands\MinecraftHandoff\` (since 2026-12-12): `machine_name=Laptop`, `server_xmx=4G`, `eula_accepted=true`, machine_id `542f9c6d-…`, no overrides. Clone of `mc-world`.
  - **Test** data folder `C:\Users\mands\MinecraftHandoff-test\`: the old one, with `Laptop (dev)`, `world_repo_url=…mc-world-test`, `server_xmx=2G` and its logs. For manual tests: `java -Dhandoff.dataDir=C:\Users\mands\MinecraftHandoff-test -jar dist\mc-handoff.jar …` (Play.cmd always uses the real folder).
  - The world clone is in `world\`. Logs are in `state\logs\` (`tool-<date>.log`, `server-console.log`).
  - **Firewall:** the user clicked *Allow* on the Java prompt, so there are inbound **Allow** rules "OpenJDK Platform binary" (TCP+UDP) for that `java.exe` on **Private and Public**. That's broader than needed. **To do (admin):** replace them with a Tailscale-only rule (`-RemoteAddress 100.64.0.0/10`, port 25565; see README).
- **Desktop:**
  - Tailscale is now on the same tailnet, at `100.73.22.9`. It was first signed into a different account; fixed.
  - It played with TLauncher so far. **From now on the user uses the Modrinth App.**
  - **Not yet set up as a host:** no Git, Java 25, tool clone, SSH key or firewall rule there.
- **Tailnet devices:** babel (laptop), the desktop, `iphone183` (offline 39 days). No grants for the friend yet (he isn't invited).
- **GitHub (user Pawapetie):**
  - `mc-handoff` (tool, pushed);
  - `mc-world-test` (test world: Fabric loader 0.20.1, installer 1.1.2, `players=pawapetie,payTVgamer`, lock FREE).
  - **`mc-world` (the real world)**, created 2026-12-12 by `init-world --players payTVgamer`: initial commit `51717cd`, Fabric loader 0.20.1, installer 1.1.2, difficulty hard, lock FREE seq 0. **No terrain yet**: the first host generates it. `config/shared.properties` `world_repo_url` points at it.
- **Laptop SSH key:** `~/.ssh/id_ed25519` ("mc-handoff laptop", `SHA256:jdf4fAL0r188opDBopdn9nkNzWef9wsiRpozX5HH9dI`), added to the Pawapetie account. GitHub's host key is pinned in `known_hosts`. **For the laptop only:** the desktop and the friend each get their own key.

## Next steps (in order)
This is the order agreed with the user on 2026-12-12.
1. ~~**Check that a played session reaches GitHub**~~ ✅ done (session 4 above).
2. ~~**Commit and push the pending docs**~~ ✅ done 2026-12-12, approved by the user, who also had the template edit reverted. The commit also records D-019 (the laptop as a third host).
3. ~~**An `add-player <name>` command**~~ ✅ done 2026-12-12 (`AddPlayer.java`, D-020, DESIGN §2, README, `AdminTests` ×6).
   - Usage: `java -jar dist/mc-handoff.jar add-player NAME` with Java 25, the Play window closed and the world FREE.
   - Not yet run against real GitHub. Its first real use will be adding the friend's name, or the user may want `pawapetie` handled.
   - `remove-player` was not built: it needs a whitelist sync (D-020).
   - The user chose to **skip** the desktop-side "safe to leave" display (2026-12-12).
4. ~~**Desktop as host.**~~ ✅ done 2026-12-12 by the user, following **[docs/SETUP-desktop.md](SETUP-desktop.md)**.
   - **The real hand-off was verified** in `mc-world-test`:
     - Desktop session `60e0e03` (12:33–12:38 local), then Laptop session `9838d6b` (12:39–12:40).
     - `payTVgamer` joined the laptop from the desktop and spawned at their saved position (17.6, 68, 3.7), not world spawn: player data carried over.
     - Stop & save then publish: APPLIED. Lock FREE seq 52; local = remote.
   - **Still unknown:** the desktop's RAM (`server_xmx`), and whether a Windows Firewall prompt appeared there despite the program rule.
   - The original sub-steps, now done:
   - Install Git for Windows and Temurin 25, create the desktop's own SSH key, and clone `mc-handoff`.
   - Fill in `local.properties`: point it at `mc-world-test` while testing; set `server_xmx` to suit the desktop's RAM (still unknown).
   - Add the Tailscale-only firewall rule.
   - Then hand the world **desktop → laptop → desktop**.
   - Ask before every install or key creation.
5. ~~**The real world**~~ ✅ done (2026-12-12):
   - ✅ Same-world check (D-022): Play, `add-player` and `status` refuse or warn when a clone's `origin` ≠ `world_repo_url`.
   - ✅ The user created `mc-world`. `init-world --players payTVgamer` ran, with `difficulty=hard` now the template default, as the user chose (random seed, survival).
   - ✅ `config/shared.properties` `world_repo_url=git@github.com:Pawapetie/mc-world.git`. The laptop's data was moved to `MinecraftHandoff-test` and its new real folder cloned `mc-world`.
   - ✅ **Desktop switched**, and the **first real session** was played (13:06–13:16 local, `2c42fe0` "Session by Desktop").
     - Checked from a scratch clone: the lock is FREE seq 12; `payTVgamer` is whitelisted (UUID `a7a288c1-…`); player data, stats and advancements are present; there are 4 overworld regions.
     - No logs, `server.properties` or `session.lock` were published.
     - Size: world tree 11.7 MB; upload 5.25 MiB; whole repo 5.4 MiB.
     - `level.dat`: difficulty **hard**, hardcore off, survival, version 26.3. **Seed `7643460115318225051`** (from `world_gen_settings.dat`).
   - `pawapetie` is not in the real world's list (no answer yet). Add it with `add-player` if wanted.
6. **The friend's Mac (Prism + PC Game Pass account).** The user and the friend planned to set this up together on the evening of 2026-12-12; ask what was done. Needed:
   - the friend's Java username, then `add-player <name>`;
   - a Mac setup guide like `SETUP-desktop.md`, if still useful;
   - Install Xcode CLT (git), Temurin 25 (aarch64), Tailscale and Prism.
   - Invite them to the tailnet with grants (`tag:mc-host`, `tcp:25565`).
   - Give them an SSH key on their GitHub account and collaborator access to both repos, then clone `mc-handoff`.
   - Set `prism_exe` and the instance in their `local.properties`.
   - `Play.app` and Prism auto-launch have **never run on a real Mac**: expect fixes.
7. **The laptop as a real host (D-019)**, set up alongside steps 4–5:
   - Tag it `tag:mc-host`.
   - Replace the broad Java firewall rules with the Tailscale-only rule (admin; see Environment).
   - Set `machine_name=Laptop`. Consider `server_xmx=4G`: 13.7 GB RAM, Ryzen 5 6600HS.
   - Lid-close action "do nothing" on AC, or keep the lid open: the sleep blocker doesn't stop lid sleep. This is a Windows setting: ask before changing it.
   - Once the real world exists: remove the test overrides, and run manual tests against `mc-world-test` in a separate data folder (`-Dhandoff.dataDir=…`).
   - **Proposed, not decided:** the joiner's Play window keeps watching the lock after launching and shows "Laptop is still saving, don't pull the key card" until it says "Saved: safe to leave". Without it, the user at the desktop has to look at the laptop's window.
   - Also: dev work happens on this machine, so build and test before hosting the real world with new code.
8. **Session 3: managing mods and server settings** (see "Start here").
   - ✅ Mods: the Server mods folder (D-023) and start screen (D-024), built and tested with fakes. A real check with real mods is next.
   - Server settings: not started; ask the user how they want to edit them.
   - `client_mods_dir` (copying mods into Modrinth) was dropped: the user doesn't want client mods synced.

## Milestones
- [x] **M0–M4:** scaffolding, design, core library, server control, Play window, launchers, build (see DESIGN.md).
- [~] **M5: real runs.**
  - Done: laptop host + real GitHub + real 26.3; the Tailscale path desktop → laptop; **a real authenticated join, with gameplay published to GitHub**.
  - Left: the desktop as host; a real two-machine hand-off; the Mac.

## Verified on real 26.3 / real GitHub / real network (2026-12-12)
- **Server log and RCON:**
  - `Done (3.980s)! For help, type "help"` is matched. RCON is up at the same moment (`RCON running on 0.0.0.0:25575`).
  - `list` parses, and `whitelist add` works over RCON (`pawapetie` resolved to a real UUID).
  - **26.3 does NOT print "All dimensions are saved".** The shutdown marker is now `Thread RCON Listener stopped` (D-017).
  - An empty server logs "Server empty for 60 seconds, pausing". RCON keeps working.
- **GitHub:** lease pushes over SSH work: acquire, heartbeats, SAVING and the final publish all landed as fresh commits.
- **`init-world`'s real download** from meta.fabricmc.net works.
- **The Windows launcher** `Play.cmd` works end to end: it finds JDK 25 (not the Java 8 on PATH) and runs a copy of the jar.
- **Tailscale address detection:** the tool found `100.83.7.41` (interface "Tailscale Tunnel") and published it as `join_address`. The desktop connected to it.
- **Online-mode** rejects an unauthenticated client (`Failed to verify username`), as intended.
- **A player added later** (`payTVgamer` in `players=`) is whitelisted by the next host. They can join, and their player data, world changes and the auto-stop all end up in one clean publish.

## Needs verification (assumptions in the code)
- **Fixed 2026-12-12 (D-021):** a tip without `lock.properties` used to parse as FREE, and Play would have reset to it and taken the lock. Now Play, recovery, `add-player` and `resetHardClean` refuse a tip missing `lock.properties` or `pack.properties`. Three tests cover it, and they fail with the guards removed.
- **Lock contention on real GitHub:** a real two-machine race and takeover; only tested locally so far.
- **Windows sleep blocker (FFM):** confirm it holds the machine awake with `powercfg /requests` while hosting.
- **Power-cut recovery on real hardware:** kill the tool and the server mid-session and check the recovery dialog.
- **The Swing window:** the user has used it, with no complaints, but there has been no deliberate review of its look.
- **Prism:** not used by the user (TLauncher), so it's low priority.

## Open questions for the user
- **The friend's Java username.** They use an Xbox Game Pass Microsoft account; confirm it's PC Game Pass or Ultimate, which includes Java Edition.
- Whether `pawapetie` should stay on the player list (the user's account is `payTVgamer`).
- Whether the friend is comfortable with the Mac setup. A step-by-step guide may help.
- How much RAM the desktop can give the server.
- Which server mods they want (for the real check of the Server mods folder).
- How they'd like to edit server settings (form in the Play window, or a settings file).

## Known limitations (by design, for now)
- **Shared server settings** (`server.base.properties` in the world repo) can only be changed **while hosting**. Edits made while Play isn't running are set aside as a `backup/…` branch at the next Play.
- **Server mod changes** apply only when the person who made them hosts. If only the friend hosts for a while, the user's changes wait in the user's folder.
- **Players' own mods** aren't managed: Minecraft names any missing mods when it refuses a join.
- **Corrupt git objects** aren't repaired automatically; the error is shown.
- **No history pruning:** repo size is logged and warned above 3 GB.
- **No mid-session checkpoints:** after a takeover, the absent host's session survives only as their local backup branch.
- **Deferred** (DESIGN.md §9): setup wizard, maintenance mode, offline play, save & shut down.
