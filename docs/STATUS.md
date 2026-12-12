# Status

_Last updated: 2026-12-12, end of session 2. Next session (3): make mods and server settings easy to manage._

## ▶ Start here next session
**Steps 1–5 are done (2026-12-12).** The real world `mc-world` is live and has had its first real session (desktop, `2c42fe0`).

**Session 3 focus (the user's words): "improving the system, make it more easily manageable, mostly in terms of installing mods and editing the server settings".**
1. **First, ask about step 6.** The user and the friend planned to set up the friend's Mac together on the evening of 2026-12-12, possibly without Claude. Record what was done, finish what's missing (see step 6), and fix anything `Play.app` needed on the real Mac.
2. **How things work today:**
   - **Mods:** `pack/mods/*.jar` in the world repo is the one list. The host mirrors it into `server/mods`, and a Prism client gets it mirrored before launch. The user's **Modrinth App** profile isn't mirrored.
   - **Server settings:** `server/server.base.properties` in the world repo. Play pins `online-mode`, the whitelist and RCON in the generated `server.properties` (D-018). They can only be changed **while hosting**; edits outside a session become a `backup/…` branch.
   - **There's no supported way to add a mod or change a setting.** Hand-editing the world repo is forbidden (CLAUDE.md, D-020, D-021).
3. **Starting ideas (not decided, discuss with the user first):**
   - **One shared "admin edit" path:** generalise `add-player`'s mechanism (D-020) to several files. It would build one fresh commit (the tip's tree plus added, replaced or removed paths), lease-push it and decide from `ls-remote`, retrying if the world moved. It would refuse unless the world is FREE, intact (D-021) and the right world (D-022).
   - **Settings:** `settings show` and `settings set key=value`.
     - Refuse pinned keys: `online-mode`, `white-list`, `enforce-whitelist`, `enable-rcon`, `rcon.*`, `server-port`.
     - Validate the common keys (difficulty, gamemode, view distance, pvp, max players, motd and so on).
     - Changes take effect at the next host start.
   - **Mods:** `mods list`, `mods add`, `mods remove`.
     - `add` would take a Modrinth slug or URL (via `api.modrinth.com`: a version for 26.3 + Fabric, sha512 checked, required dependencies offered) or a local `.jar`.
     - Warn that world-generation mods only affect chunks not yet generated; the world already has terrain.
     - Keep jars under the 95 MB limit and watch the repo size.
   - **Clients:** a `client_mods_dir` setting so Play mirrors `pack/mods` into the user's **Modrinth** profile `mods` folder (check Modrinth's real folder layout first). Prism already works.
   - **Maybe a "Manage" window** in the Swing tool over the same commands, so the friend can use it without a terminal.
4. **Still open from session 2:**
   - step 7, laptop hosting chores: firewall tightening, lid setting, `tag:mc-host`;
   - the desktop's RAM, and whether a Windows Firewall prompt appeared there;
   - whether to add `pawapetie` to the real world.

**Launchers (user decision, 2026-12-12):**
- **The user** launches with the **Modrinth App**, not TLauncher or Prism. Play can't start Modrinth, so it hosts and shows the address, and the user opens Modrinth and joins `localhost`. Once mods exist, a `client_mods_dir` setting should copy `pack/mods` into the Modrinth profile's `mods` folder. Check Modrinth's real folder layout before building that.
- **The friend** launches with **Prism** (already supported: `--launch <instance> --server`), signed in with an **Xbox Game Pass Microsoft account**. That's a real Java licence only on **PC Game Pass / Game Pass Ultimate**, not console-only Game Pass, and it lasts only while subscribed. That satisfies D-018. Their Java username is still unknown.

**The user's Java account is `payTVgamer`** (UUID `a7a288c1-b779-4949-926c-9a97af0e34d7`). `pawapetie` is also on the list and is a real account (`8b8a384e-…`); ask whether to keep it.

**Answer the user gave to "testing or ready?":** still testing. It's a working prototype, not yet for everyday use.

## Where we are
- **Code:** PoC complete, plus `add-player`, the damaged-world guard and the same-world check (2026-12-12). `tool\build.ps1 test` → **48 passed, 0 failed** (333 s, 2026-12-12).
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
8. **Session 3: managing mods and server settings** (see "Start here"). This covers the old step 8, Mods + `client_mods_dir`, and step 9, changing settings outside a session.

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
- The mod list for `pack/mods`, if any.

## Known limitations (by design, for now)
- **Shared server settings** (`server.base.properties` in the world repo) can only be changed **while hosting**. Edits made while Play isn't running are set aside as a `backup/…` branch at the next Play.
- **Corrupt git objects** aren't repaired automatically; the error is shown.
- **No history pruning:** repo size is logged and warned above 3 GB.
- **No mid-session checkpoints:** after a takeover, the absent host's session survives only as their local backup branch.
- **Deferred** (DESIGN.md §9): setup wizard, maintenance mode, offline play, save & shut down.
