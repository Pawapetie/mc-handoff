# Status

_Last updated: 2026-12-15, session 9 (the new laptop is set up and has hosted; only retiring the old Lenovo remains, D-034). `mc-world` is at `4a361e1` ("Session by Laptop: Tue 15 Dec, 16:03 → 16:09", the new laptop's first). See "Start here"._

**Session 9, the new laptop set up (2026-12-15), following the package's `CLAUDE.md`:**
1. **Preflight:** all 27 package files matched `SHA256SUMS.txt`. Git 2.56.1 (identity `Pawapetie` already set), Temurin JDK 25 already installed, Tailscale already logged in, 16 GB RAM (→ `server_xmx=4G`). No `gh` CLI, so the key was added on the website.
   - **Surprise:** the old Lenovo is called **`ideapad`** in the tailnet, not `babel`; same address `100.83.7.41`. The user confirmed it's the old laptop.
2. **Done:**
   - Claude's project memory and chats are in `~/.claude/projects/C--Pi-Claude-Projects-Minecraft-Server` (19 files, hashes checked).
   - New SSH key "mc-handoff new laptop" was added on GitHub. GitHub's host key was pinned and checked (`SHA256:+DiY3wvv…`).
   - Two clones at `e91b197`: the dev folder (this one) and the Play copy `C:\mc-handoff`. A Desktop shortcut "Play" points to the latter.
   - `state/local.properties` was written without a `machine_id`. No `java_home.txt` is needed, because the JDK is under Eclipse Adoptium. `HANDOFF_DRYRUN` printed the right ROOT and JDK.
   - Both snapshots were copied to `~/MinecraftHandoff/snapshots/`: same SHA-256 and sizes, and `git bundle verify` is okay (full history `main` = `6a060d8`). The old logs are in `state/logs/old-laptop/`.
   - Firewall rule "Minecraft (Tailscale only)" (TCP 25565, the JDK's `java.exe`, `100.64.0.0/10`, all profiles). No Windows prompt appeared, and no other Java rules exist.
3. **First real session from the new laptop:**
   - Before it, `mc-world` was `c2fede6`. The Mac had played 4 sessions (Mon 14 Dec 05:57 → Tue 15 Dec 07:10 local) after the old laptop's last session `3bc8186` (13 Dec 18:50Z). Session 8's "`mc-world` is at `3bc8186`" was the old laptop's own clone, which hadn't fetched them.
   - The laptop **hosted**, `payTVgamer` joined from the desktop, Stop & save was CLEAN, and the publish was APPLIED.
   - **The history trim** kept 5 of 6 save points and pushed **5 objects** (the session 7 fix works on a real trim). `520926b` has the same tree as the Mac's `c2fede6`.
   - **Checked:**
     - the new `machine_id` is `0555285d-…` (not `542f9c6d-…`);
     - remote `main` = the local clone = `4a361e1`, authored `Laptop <0555285d-…@mc-handoff.local>`;
     - the lock is FREE (seq 1592), the clone clean, no journal.
   - The size is ~237 MB of 1 GB (on the start screen and in `status`).
4. **Admin tools:** `status` prints the lock, size and 5 save points. `restore` with no target lists the 5 save points and both snapshot files (nothing pushed).
5. **Dev check:** `tool\build.ps1 test` → **76 passed, 0 failed** (515 s). The rebuilt `dist\mc-handoff.jar` was restored, not committed.

**Session 8, moving to a new laptop (2026-12-15):**
1. **Why:** the Lenovo laptop (Host C, the dev machine) must be returned within 1–2 weeks. The new laptop already has Java, Git, Docker and Claude Code (same account) and the user's other projects. The user wants "full control" there, and no placing files by hand.
2. **Checked on the old laptop (read-only):**
   - The tool repo was fully pushed (`b4d953a`).
   - The world clone = remote `3bc8186`: clean, no backup branches, no `session.journal`.
   - Server mods = `pack/mods` (12 jars), so nothing was waiting to publish.
   - **Only on the old laptop:**
     - the snapshots: `full-history-20261213-before-first-trim.bundle` 241,000,826 B and `world-20261213-1607Z-11da654.bundle` 115,441,853 B;
     - Claude's project folder: 13 MB;
     - the logs: 0.2 MB.
3. **The user decided (D-034):**
   - a new SSH key;
   - the name stays `Laptop`, with a fresh `machine_id` (never copied);
   - Play from a separate copy `C:\mc-handoff`;
   - bring over the snapshots, Claude memory + chats, and logs, but not the test-world folder;
   - one package plus instructions for Claude on the new laptop.
4. **Packed:** `C:\Users\mands\mc-migration.zip` on the old laptop. Its `CLAUDE.md` is the step-by-step for Claude on the new laptop: what to do with each folder, the key, the clones, `local.properties`, the firewall, a first real session, the checks, the docs, and retiring the old laptop. `SHA256SUMS.txt` covers every file.

**Session 7, the GitHub storage limit (2026-12-13):**
1. **Problems found** (measured from a fresh bare clone, read-only):
   - `mc-world` was 25 commits and a **191.7 MiB** download. The current world is ~130 MiB of that; **region files are 93%** of the history.
   - A quiet session rewrites ~17–19 MiB of region files (+3–12 MiB to the history); the 5.5-h exploring session added 86.6 MiB.
   - The laptop's own `.git` was **241 MiB**, bigger than GitHub's copy: 1,633 loose objects (172 MiB) never packed, because the tidy-up waited for 2,000.
   - The only warning was a log line at 3 GB of the *local* copy.
   - **GitHub's docs (read 2026-12-13):** "ideally less than 1 GB, and less than 5 GB is strongly recommended"; 10 GB on disk is a "recommended maximum"; no hard repo block (Support emails if a repo is too heavy); files warn at 50 MiB and are blocked at 100 MiB; pushes are limited to 2 GB each and 6 per minute per repo; nothing says when unreachable data is deleted after a history rewrite, and Support only removes *sensitive* data.
2. **The user's requirements:**
   - 5 sessions on GitHub;
   - snapshots on demand, on this laptop, 10 GB budget;
   - aim under 1 GB, warn at 1 GB;
   - a new repo only as the last resort;
   - trim at every session end, automatically; the friend never deals with it;
   - the world stays a black box, and chunk trimming waits until the world is old;
   - the size shown only on the user's computers;
   - a `restore` command built now.
   
   Corrected for the user: a trim doesn't overwrite anything. It drops old history, and GitHub frees it on its own schedule.
3. **Built (tool 0.4.0, D-030 to D-033, DESIGN §3.3, §4.6, §5.2 steps 1 and 8, §7 rows 25–29):**
   - **History trim** (`lock/HistoryTrim.java`): after every publish, keep the newest 5 save points (runs of the same `server/`+`pack/` trees). The kept commits are re-created byte-exact apart from the parent and pushed as one lease push; journal-free. Runs before "Safe to leave" ("Finishing up…").
   - **Local clean-up:** "Tidying up…" also runs when ≥100 MB is loose or unreferenced.
   - **Size:** `rev-list --disk-usage` of `origin/main`, written to `state/world-size.properties`; shown on the start screen with `show_storage=true`, orange at 1 GB; also in `status`.
   - **`snapshot`** (`app/Snapshot.java`): a bundle of a parentless copy of the latest saved world in `~/MinecraftHandoff/snapshots/`.
   - **`restore`** (`app/Restore.java`): lists save points and snapshots, dry run by default, `--yes` to push; keeps today's lock and player list; FREE only.
   - New settings in `config/shared.properties`: `history_keep_sessions=5`, `world_size_warn_mb=1024`, `snapshot_budget_gb=10`. Local `show_storage`.
   - Docs: DESIGN, DECISIONS, README, SETUP-desktop (`show_storage` one-liner), CLAUDE.md (conventions).
4. **Tests:** `tool\build.ps1 test` → **76 passed, 0 failed** (603 s, 2026-12-13). New: UnitTests ×3 (save points, rebuilt commits, size line and file), **HistoryTests ×6** (byte-exact trim; losing a race to Play; GitHub unreachable; the controller trims at session end and an old copy catches up without a backup; takeover + trim still backs up; tidy-up frees dropped data), AdminTests ×4 (`snapshot`; `restore` from a snapshot and a save point, then the next host plays it; refuses while someone plays and loses races safely; unknown and damaged targets).
5. **Real checks:** on `mc-world-test` with real GitHub, JDK 25, test data folder `C:\Users\mands\MinecraftHandoff-test`:
   - **Trim** (run through `HistoryTrim.run`, the code Play calls at session end, from a scratch harness that refuses anything but the test world): 13 commits / 13 save points → **5 commits**, root parentless, all 5 trees unchanged, lock FREE seq 52 untouched; a fresh clone is 17.2 MiB and passes `fsck`. The old chain included the 2026-12-12 hand-edit incident commits; they were simply rebuilt as save points.
   - **`status`** prints the size (19 MB) and the save points. **`snapshot`**: a 7 MB bundle of the latest saved world (`world-20261212-0540Z-f67724a.bundle`).
   - **`restore`**: the list, a dry run (nothing pushed), `restore 92f9562 --yes` (differs from `92f9562` only in `lock.properties`), the same again → "already restored", then `restore world-…-f67724a.bundle --yes` → a tree byte-identical to `f67724a`. Lock FREE seq 52 throughout, players kept, no leftover `refs/handoff/*`. `mc-world-test` is now `d4d98f3` (7 save points, trimmed at its next session end).
   - **Start screen** (rendered offscreen with the tool's `PlayWindow`): "World on GitHub: about 19 MB of 1 GB · 7 save points · checked …" in grey; over the limit, the orange warning.
   - **Clean-up timing** on a copy of the laptop's real `.git` (1,636 loose objects, 172 MiB loose + 70 MiB packed): `reflog expire` + `gc --prune=now` took **16 s**, 241 → 199 MiB. The laptop's next Play will tidy (loose ≥ 100 MB).
   - CLI output from Git Bash shows `→`/`—` as `?`/`�` (Java writes the Windows code page to a pipe); the commit messages themselves are UTF-8. Cosmetic.
   - During these checks the friend was hosting `mc-world` on tool 0.3.0 (MacBook, since 13:35Z, seq 836 at 15:45Z); nothing touched `mc-world`.
6. **The first real trim happened early, from this laptop (2026-12-13 16:08Z):**
   - **Cause:** `launchers\windows\Play.cmd` on this laptop runs **this dev folder's** `dist\mc-handoff.jar`, and every `build.ps1` run (tests included) rebuilds it. So uncommitted 0.4.0 went live in the laptop's real Play.
   - **Sequence:**
     - 16:03Z: the user pressed Play, it tidied this copy (11 s, 1,636 loose objects packed), and joined the friend.
     - 16:06Z: the friend's 5-hour session ended (`cbaa0db`, published by 0.3.0).
     - 16:07Z: Play again: hosted for 12 s, published `6a060d8`, and **trimmed `mc-world` 26 commits → 5 save points** (`11da654`).
   - **Checked:**
     - all 5 kept commits are byte-identical to `6a060d8`, `cbaa0db`, `0de49d8`, `0a4b6f7` and `ace3ff0`, apart from the parent;
     - the root has no parent; fresh clone `fsck` OK;
     - lock FREE seq 860.
   - **Full-history backup:** taken afterwards from the laptop's copy, where the old objects were still present (no reflog; the next tidy would have pruned them): `C:\Users\mands\MinecraftHandoff\snapshots\full-history-20261213-before-first-trim.bundle`, 241 MB, `main` = `6a060d8`, 26 commits. Read back into a fresh repo, and `fsck` passes.
   - **Found: that trim re-uploaded 175 MiB (43 s).** Git chooses what to push by commit ancestry, and the rebuilt chain shares none with GitHub's. **Fixed (tool 0.4.0, D-030, DESIGN §4.6):**
     - before each trim, `repack -a -d --write-bitmap-index` (6.5 s after the friend's 5-hour session, measured on a copy);
     - then a bitmap count of what the push would send; it skips unless that is only the rebuilt commits.
   - **Results of the fix:**
     - the same push is **498 bytes**;
     - on `mc-world-test` the fixed trim pushed **5 objects** in ~3 s (7 → 5 save points, tip world unchanged, fresh clone OK);
     - new regression check: the test fails without the fix (46 world objects re-sent).
   - **Desktop and Mac** still run 0.3.0 and never trim until the tool is pushed. They handle the trimmed history as designed (reset to the tip, no backup branch).
7. **Lesson:** on this laptop, building is deploying. Either play from a separate tool clone (like the desktop's `C:\mc-handoff`) or don't build untested changes while the user might press Play.

**Session 6, world check (2026-12-13 ~13:20 UTC, from a scratch bare clone; read-only):**
- **24 commits; a full clone is 191.7 MiB** (960 objects), up from 59.0 MiB at the end of session 5. Lock FREE seq 713, holder Laptop; the laptop's clone = remote `0de49d8`, clean.
- **Tracked tree 141.1 MB**: overworld `region/` 123.9 MB (36 files, largest 9.7 MB), `entities/` 5.2 MB, `poi/` 1.0 MB, `pack/mods` 10.6 MB.
- **The last session added most of it:** `0de49d8` Laptop 14:25–19:59 local (5.5 h, both players, the friend joining from the Mac). The tree went 38.5 → 141.1 MB and the push added **86.6 MiB** (publish took 31 s). Full chunks went **1,807 → 10,182** (18,446 chunks in all, the rest proto-chunks at the edges). Area: x −1024…1535, z −2560…2047 (plus one stray proto-chunk in `r.0.12`). Still no Nether or End chunks.
- **Per-session cost:** sessions that explore little still add 3–12 MiB, because any changed chunk rewrites its whole region file. Exploring adds far more.
- **Players:** `payTVgamer` 6.9 h played, 0 deaths, level 24, iron armour. `_MrChippy_` 5.9 h, 3 deaths, level 18, diamond chestplate. Both are at the base near spawn (560, 72, 384).
- **The console was used for real:** `gamerule players_sleeping_percentage 0` and `gamerule spawn_phantoms false`. Logged, and saved in `game_rules.dat`.
- **Server log, last session:** no "Can't keep up". There was one burst of 57 "Oak Boat moved too quickly" warnings at 19:24, and 674 "standing on air - force-sending blocks below" lines (vanilla `ServerGamePacketListenerImpl`, not a mod; they started with fast exploring).
- **World generation check (the user: "the world feels dull, biomes huge, ~1000-block ocean; is it generated correctly?"). Verdict: it is vanilla.**
  - `world_gen_settings.dat`: `minecraft:noise` + `multi_noise` preset `minecraft:overworld`, settings `minecraft:overworld` (not Large Biomes, not Amplified), seed `7643460115318225051`. Datapacks: `vanilla` + `fabric-convention-tags-v2` (tags only).
  - Mods that touch generation: **Fast Noise** (`zfastnoise`: replaces `populateNoise` and `populateBiomes`) and **C2ME** (worldgen optimisations, native math). Both claim vanilla parity. FerriteCore was the only mod for the first 675 full chunks (before `f0834dc`).
  - **Test:** Mojang's signed `server-26.3.jar` (`jarsigner`: verified, CN=Mojang), run with **no mods** in the scratch folder, same seed, regenerated 50 tiles of 16×16 chunks (9,870 of the real world's 10,182 explored chunks), then compared chunk by chunk.
  - **Biomes: identical in all 10,067 chunks** (every 4×4×4 cell, before and after the mods). World spawn identical (560, 72, 384).
  - **Blocks:** in 150 random untouched chunks generated with the mods, 99.76% identical. The 0.24% are decorations: tree leaves and logs, leaf litter, granite/diorite/andesite blobs, coal ore, seagrass, kelp. **Control: a second clean vanilla run, in reverse order, differs from the first by 0.19%** with the same kinds of block (decorations that overlap chunk borders depend on generation order). So the mods add nothing measurable.
  - The ocean north of the base really is ~1,000–1,500 blocks wide (x=560: z 224 → −1296), and vanilla makes the same ocean.
  - Nearest biomes and structures from the base (vanilla `/locate`, valid for the real world): see the session 6 answer; e.g. cherry grove 1,360 SE, jungle 2,310 NW, desert 5,000 NW, badlands 6,100 NW, plains village 475 SE, trial chambers 336 NE, ancient city 768 S, stronghold 1,572 SE.
  - **Lesson for scratch servers:** 26.x pauses an empty server after 60 s (`pause-when-empty-seconds`), and forceloaded chunks then stop generating. Set it to `0` for a headless generation run.
- **Small bug found:** **`.DS_Store` is committed at the world repo root** (added by MacBook `b553965`). Publish runs `git add -A`, and the world `.gitignore` (`world-template/dot-gitignore`) doesn't list it. Harmless (6–10 KB) but untidy. **Proposed, not done:** ignore `.DS_Store` (and `Thumbs.db`/`desktop.ini`) through the clone's `.git/info/exclude` or the template, and drop the committed copy in a normal session publish. Ask first.

**Session 5 in short:**
1. **Wrote [docs/SETUP-mac.md](SETUP-mac.md)** (the user's request). **Part A** is for the user: share `mc-handoff` and `mc-world` on GitHub, invite the friend to the tailnet, the grants policy, and `add-player`. **Part B** is for the friend: Xcode CLT (git), Temurin 25 aarch64 `.pkg`, Tailscale, their own SSH key, the invitations, Prism (instance **`SharedWorld`**, 26.3 + Fabric **0.20.1**), the clone in `~/mc-handoff`, Play.app on the Dock, `local.properties`, a three-part hand-off test, and "if something goes wrong".
2. **Placeholders** (the user: the friend doesn't know his account name yet): `FRIEND_GITHUB_NAME`, `FRIEND_TAILSCALE_LOGIN`, `YOUR_TAILSCALE_LOGIN`. They're listed at the top of the guide. **The friend's Minecraft name is `_MrChippy_`** (the user, 2026-12-12); it's filled in at A4.
3. **The user decided:**
   - **D-028:** no Tailscale tags. The friend may reach only `tcp:25565` on the user's devices. A tagged device loses its user identity, so D-006's tags would have needed extra rules for the user's own hosts.
   - **D-029:** the Mac goes straight to the real world, with no test-world phase.
   - DESIGN §11 and the README were updated to match.
4. **Checked in the code for the guide:**
   - Prism falls back gracefully when it's misconfigured: the host is told to join `localhost`, and a joiner is shown the address.
   - `.DS_Store` files are ignored in the Server mods and Server settings folders (only `.jar` files are read, and hidden files are skipped).
   - Spaces in `prism_exe` are fine (`Props` doesn't escape).
   - The launcher script is mode 100755 with LF endings (`.gitattributes`).
   - All 12 real server mods are server-side, so the friend's client needs only Fabric Loader.
5. **Not verified:** the Tailscale grant syntax and the Prism details (macOS bundle name, data folder, the instance folder named after the instance, menu names). tailscale.com and prismlauncher.org refused automated fetches. Prism's `--launch`/`--server` flags and the hand-off to a running Prism were confirmed in its source. The guide reads Prism's program name from its `Info.plist` and checks that the instance folder exists, so a wrong guess shows up as PROBLEM rather than failing silently.
6. **Seen, not reviewed:** the real world has a session after STATUS's last entry: `c2b0762` "Session by Laptop: Sat 12 Dec, 19:12 → 19:13".
7. **`_MrChippy_` added to `mc-world`** (`e70475a`), with the user's OK. It was `add-player`'s first real run. The first attempt was refused because a Play window was open on the laptop: the guard worked. Only `pack.properties` changed, and the lock stayed FREE.
8. Docs committed and pushed with the user's OK: `2a33499`.
9. **The friend's Mac is up and running ✅** (the user: "everything is up and running fine"). Claude checked `mc-world` from a scratch bare clone afterwards:
   - `8341086` **Laptop** 19:54–19:56 local: `_MrChippy_` was whitelisted and made an operator (level 4), and **joined the laptop** over Tailscale; his player data was created.
   - `4d1c694` **"Session by MacBook" 20:15–20:19: the first session hosted on a Mac.** Both `_MrChippy_` and `payTVgamer` played: their player data and stats changed. So the user joined the Mac, and the Mac's Play.app, server, Tailscale address and publish all worked.
   - `886fc34` **Laptop** 20:20–20:23: both played again, so the hand-off went Mac → laptop.
   - Lock FREE seq 68, holder Laptop. `players=payTVgamer,_MrChippy_`. The whitelist UUID `0f968890-…` is a real account (version 4). No `.DS_Store` committed.
   - **Not reported:** whether A3 (the Tailscale policy) was saved; what caused B6's "SharedWorld instance not found"; and whether Prism opened Minecraft by itself on the Mac. Ask next time; the friend's `~/MinecraftHandoff/state/logs/` would tell.

**Session 4 in short:**
1. **Status check of the real world.** The user added real server mods themselves, through the Server mods folder on the **real world** (laptop hosting, desktop playing), and played. Checked by Claude from the laptop's real data folder, everything is healthy:
   - **Real mods check: passed.** Laptop session 14:27 added FerriteCore. Session `f0834dc` (16:53–17:07 local) added 11 more: Fabric API 0.169.0, Lithium, C2ME (alpha), ScalableLux (alpha), Krypton, ServerCore, TT20, VTPS, Cloth Config, ZConfig, Fast Noise.
     - The server loaded 88 mods (bundled modules included) and was ready 12 s after Play.
     - `payTVgamer` joined from the desktop and played about 11 min. Stop & save was CLEAN, and SAVING and the publish were APPLIED.
     - `pack/mods` = `server-mods` = `server-mods.synced` (12 jars, 10.6 MB). The mods' `server/config/` files are published too (c2me, ferritecore, lithium, servercore, tt20, zfastnoise).
   - **Lock FREE seq 46; local = remote `f0834dc`;** working tree clean; nothing running.
   - **Chunks are still vanilla zlib**, so the world stays readable without C2ME.
   - **World:** 3,418 overworld chunks; no Nether or End yet. The tracked world tree is 20 MB.
   - **Player:** 27.5 min played, no deaths, food 6/20, empty inventory. The items (30 oak logs, wooden sword and axe) are in a chest at (550, 71, 377) beside the crafting table.
2. **Bug fixed and pushed (`0fa42e6`, with the user's OK):** `ModPlan.BUILT_IN` lacked `mixinextras`. Fabric Loader ≥0.15 provides it, so Lithium got a false "needs mixinextras … or the server won't start" warning.
3. **Server manageability, built (tool 0.3.0).** The user: "there is no console or config file in which I can interact with the server at all, which is extremely crucial." They picked each option: a console in the host window plus operators, every listed player as an operator, and a settings folder with a restart button.
   - **Server console (D-025):** a panel in the host's Play window showing the live server log, with a command box (RCON; `/` optional; ↑/↓ history). `stop` means Stop & save.
   - **Operators (D-026):** every name in `players=` gets `op` at each server start, so in-game `/commands` work from the desktop while the laptop hosts.
   - **Server settings folder (D-027):** `~/MinecraftHandoff/server-settings/` with `server.properties` (↔ `server/server.base.properties`) and `config/` (↔ `server/config/`). It uses the same three-way sync as mods (now the shared `SyncedFolder` class) and is checked before use: managed keys refused (`online-mode`, whitelist, port, RCON, and now **`level-name`**, pinned to `world`), bad values refused, changes listed `old → new`.
   - **Restart server button (D-027):** applies waiting mod and settings changes mid-session, under the same lock. A failed start is undone and the server starts as before.
   - Tests: **63** (6 new). The full run gave 62/63: an old join test expected the previous wording ("will be added", now "will be used"). Fixed, then re-run on the final build with every new and affected test. Docs: DESIGN §3, §3.1, §3.2 (new), §5.1, §5.2, §9, §10; README; DECISIONS D-025–D-027.
4. **First real use of 0.3.0, on the real world** (laptop hosting, 18:02–18:03 local, commit `761d56a`):
   - Server ready in 12 s; `op payTVgamer` → "Made payTVgamer a server operator". `server/ops.json` (level 4, the real UUID) was published with the session.
   - The user typed `time set day` in the console: **"it worked just fine"** (the user's words).
   - Stop & save: CLEAN, SAVING and the publish were APPLIED. Lock FREE seq 49; local = remote `761d56a`.
   - The `server-settings` folder was created and filled (`server.properties` + `config/`).
   - **Not tried yet:** Restart server, a real settings edit, in-game commands as an operator (nobody joined that session), and a deliberate look at the window layout.
5. The user ended the session there ("log it and call it a day").

## ▶ Start here next session
0. **Retire the old Lenovo (D-034).** The new laptop is set up and has hosted and published a real session (session 9), so only the retirement remains (step 14 of the package's `CLAUDE.md`):
   - stop pressing Play on the old laptop;
   - on it: check there's no `session.journal` and the lock isn't held by `542f9c6d-…`;
   - delete GitHub key "mc-handoff laptop" (`SHA256:jdf4fAL0…`);
   - remove **`ideapad`** (formerly `babel`, `100.83.7.41`) from the tailnet;
   - delete its project data (ask first), or reset Windows;
   - record it here, then delete the `mc-migration` package on the new laptop (ask first).
1. **Storage work (session 7, tool 0.4.0): rollout.** The user approved everything on 2026-12-13.
   1. ✅ Full-history backup (see Session 7 item 6).
   2. ✅ The laptop has `show_storage=true`. **The desktop:** the user runs the one-liner at the end of SETUP-desktop.md.
   3. ✅ Committed and pushed 2026-12-13 ("History trim, snapshots, restore and the size display"). Every computer updates at its next Play, so the friend's Mac trims from its next session end on.
   4. ✅ First real trim of `mc-world` (16:08Z, from the laptop; checked).
   5. ✅ **On the new laptop (session 9):** its first trim pushed "(5 objects)", and its fresh clone never held the dropped data. Still open: the Mac's trim line, via the friend's log if possible. _Original note, for the old laptop:_ the 21 dropped commits' data (~80 MB) leaves the laptop's copy, either through "Tidying up…" at the start (if ≥ 100 MB is unreferenced) or the trim's repack at the end. Then check `.git` ≈ the GitHub size (~173 MB). Check the next trim's log line says "(5 objects)" (or the kept commit count), on the laptop and, via the friend's log if possible, the Mac.
   6. ✅ First real snapshot (16:40Z): `world-20261213-1607Z-11da654.bundle`, 110 MB, the world as of the 23:07 session. The snapshots folder holds 2 files, 340 MB of 10 GB (with the full-history backup). Next ones: when the user asks.
   7. Later: watch the size line. If it creeps toward 1 GB with only 5 save points, the world itself is big. Next would be chunk trimming (only once the world is old, DESIGN §9) or fewer save points; a new repo only as the last resort (D-030).
2. **Mac follow-ups (low priority, it works):**
   - Ask whether **A3 (the Tailscale grants)** was saved. If not, help fill in the logins; the friend currently has the tailnet's default access to the user's devices.
   - Ask what caused **B6's "SharedWorld instance not found"**, then make B6 find the instance by itself (for example by `name=` in `instance.cfg`), as promised to the user. Record the real Prism paths in SETUP-mac.md, and remove "never run on a real Mac" there and in DESIGN §8 once confirmed.
   - Fill in the remaining placeholders in SETUP-mac.md (`FRIEND_GITHUB_NAME`, the Tailscale logins) if the user wants them recorded.
2. **Still to try with 0.3.0** (whenever the user plays next): Restart server with a real settings edit (e.g. `view-distance` or `motd`, or `config/c2me.toml`). Check that the real server restarts with it, that the desktop player can rejoin, and that the session publishes it. The ports (25565, RCON 25575) must be free right after the stop: if a restart reports a bind error, add a short wait before starting again. Also: in-game commands as an operator from the desktop, and a look at the window layout.
3. **Ask first, still unanswered:** whether to add `pawapetie` to the real world (with D-026 it would also become an operator).
4. **Still open from session 2:**
   - step 7, laptop hosting chores: firewall tightening, lid setting, `tag:mc-host`;
   - the desktop's RAM, and whether a Windows Firewall prompt appeared there.
5. **Not built (ideas the user may want):** a console on the joiner's window (D-025 says why not); a way to keep someone from being an operator (D-026); downloading mods from Modrinth by name; Minecraft / Fabric version upgrades.

**Launchers (user decision, 2026-12-12):**
- **The user** launches with the **Modrinth App**, not TLauncher or Prism. Play can't start Modrinth, so it hosts and shows the address, and the user opens Modrinth and joins `localhost`. Once mods exist, a `client_mods_dir` setting should copy `pack/mods` into the Modrinth profile's `mods` folder. Check Modrinth's real folder layout before building that.
- **The friend** launches with **Prism** (already supported: `--launch <instance> --server`), signed in with an **Xbox Game Pass Microsoft account**. That's a real Java licence only on **PC Game Pass / Game Pass Ultimate**, not console-only Game Pass, and it lasts only while subscribed. That satisfies D-018. Their Java username is still unknown.

**The user's Java account is `payTVgamer`** (UUID `a7a288c1-b779-4949-926c-9a97af0e34d7`). `pawapetie` is also on the list and is a real account (`8b8a384e-…`); ask whether to keep it.

**Answer the user gave to "testing or ready?":** still testing. It's a working prototype, not yet for everyday use.

## Where we are
- **Code (session 7, 2026-12-13):** tool **0.4.0** adds the history trim, local tidy-up, size display, `snapshot` and `restore` (D-030–D-033). `tool\build.ps1 test` → **76 passed, 0 failed** (2026-12-13).
- **Code (before):** PoC complete, plus `add-player`, the damaged-world guard and the same-world check (2026-12-12), plus the **Server mods folder and start screen** (session 3, D-023/D-024), plus the **server console, operators, Server settings folder and restart** (session 4, D-025–D-027; tool 0.3.0). `tool\build.ps1 test` → **63 passed, 0 failed** (2026-12-12, session 4).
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

## Environment (as of 2026-12-12; laptops updated 2026-12-15)
- **New laptop** (since 2026-12-15, D-034; dev machine and real host, name `Laptop`). ASUS Vivobook 15 (X1504VA), Intel Core 5 120U, **16 GB RAM**, Windows 11 Home Single Language, Wi-Fi only, battery:
  - Tailscale name **`vivobook`**, **`100.103.254.70`**, logged in as `pawapetie@…`. Its Wi-Fi LAN IP is `192.168.1.124` (profile Public; Tailscale is Private).
  - JDK: `C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot`. `java` on PATH is that Temurin 25, then Oracle's `java8path`; still use full paths.
  - Data folder `C:\Users\User\MinecraftHandoff\`: `machine_name=Laptop`, `server_xmx=4G`, `show_storage=true`, `eula_accepted=true`, machine_id **`0555285d-…`** (fresh, never copied), Prism not configured (the user plays with Modrinth). Snapshots in `snapshots\`; the old laptop's logs in `state\logs\old-laptop\`.
  - **Play runs from `C:\mc-handoff`** (Desktop shortcut "Play"); dev folder `C:\Pi\Claude Projects\Minecraft_Server`. Building here changes nothing live; pushing to `mc-handoff` main deploys.
  - SSH key `~/.ssh/id_ed25519`, **"mc-handoff new laptop"**, `SHA256:3zKnb9FNqqoeXnJvomwTgJcQybVmmjE3aHFnAJ02w/g`, on the Pawapetie account. GitHub's host key is pinned in `known_hosts`.
  - **Firewall:** a single inbound rule, "Minecraft (Tailscale only)": TCP 25565, program = the JDK's `java.exe`, remote `100.64.0.0/10`, all profiles. Redo it if Java moves to a new folder.
  - No test-world folder (recreate from `mc-world-test` when needed).
- **Old laptop (Lenovo), retiring** (D-019 → D-034; 13.7 GB RAM, Ryzen 5 6600HS, battery). Don't press Play there any more:
  - Tailscale name **babel** in the notes, shown as **`ideapad`** on 2026-12-15; `100.83.7.41`, logged in as `pawapetie@…`. Its Wi-Fi LAN IP is `192.168.1.101` (profile Public).
  - JDK: `C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot`.
  - **Real** data folder `C:\Users\mands\MinecraftHandoff\` (since 2026-12-12): `machine_name=Laptop`, `server_xmx=4G`, `eula_accepted=true`, machine_id `542f9c6d-…`, no overrides. Clone of `mc-world`.
  - **Test** data folder `C:\Users\mands\MinecraftHandoff-test\`: the old one, with `Laptop (dev)`, `world_repo_url=…mc-world-test`, `server_xmx=2G` and its logs. For manual tests: `java -Dhandoff.dataDir=C:\Users\mands\MinecraftHandoff-test -jar dist\mc-handoff.jar …` (Play.cmd always uses the real folder).
  - The world clone is in `world\`. Logs are in `state\logs\` (`tool-<date>.log`, `server-console.log`).
  - **Firewall:** the user clicked *Allow* on the Java prompt, so there are inbound **Allow** rules "OpenJDK Platform binary" (TCP+UDP) for that `java.exe` on **Private and Public**. That's broader than needed. **To do (admin):** replace them with a Tailscale-only rule (`-RemoteAddress 100.64.0.0/10`, port 25565; see README).
- **Desktop:**
  - Tailscale is now on the same tailnet, at `100.73.22.9`. It was first signed into a different account; fixed.
  - It played with TLauncher so far. **From now on the user uses the Modrinth App.**
  - **Not yet set up as a host:** no Git, Java 25, tool clone, SSH key or firewall rule there.
- **Tailnet devices (2026-12-15):** `vivobook` (new laptop), `ideapad` (old laptop, to be removed), `pawapetie-pc` (the desktop, `100.73.22.9`), `iphone-17` (offline), and the friend's MacBook Air (since session 5). The friend `_MrChippy_` is a member; whether the D-028 grants are saved is unknown.
- **The friend's MacBook** (Apple Silicon): `machine_name=MacBook`, Prism instance `SharedWorld`, tool clone `~/mc-handoff`. Its RAM and `server_xmx` weren't reported.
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
6. ~~**The friend's Mac (Prism + PC Game Pass account).**~~ ✅ **Up and running** (session 5): first MacBook-hosted session `4d1c694`, with hand-offs to and from the laptop (see Session 5). Guide: **[docs/SETUP-mac.md](SETUP-mac.md)**. Original list:
   - ~~`add-player _MrChippy_` (A4)~~ ✅ `e70475a`;
   - GitHub collaborator access to `mc-handoff` and `mc-world` (A1);
   - the tailnet invite and the grants policy with no tags (A2, A3; D-028);
   - the friend's own setup (Part B) and a real hand-off on `mc-world` (D-029).
   - `Play.app` and Prism auto-launch have **never run on a real Mac**: expect fixes.
7. **The laptop as a real host (D-019)**, set up alongside steps 4–5:
   - Replace the broad Java firewall rules with the Tailscale-only rule (admin; see Environment).
   - Set `machine_name=Laptop`. Consider `server_xmx=4G`: 13.7 GB RAM, Ryzen 5 6600HS.
   - Lid-close action "do nothing" on AC, or keep the lid open: the sleep blocker doesn't stop lid sleep. This is a Windows setting: ask before changing it.
   - Once the real world exists: remove the test overrides, and run manual tests against `mc-world-test` in a separate data folder (`-Dhandoff.dataDir=…`).
   - **Proposed, not decided:** the joiner's Play window keeps watching the lock after launching and shows "Laptop is still saving, don't pull the key card" until it says "Saved: safe to leave". Without it, the user at the desktop has to look at the laptop's window.
   - Also: dev work happens on this machine, so build and test before hosting the real world with new code.
8. **Sessions 3–4: managing mods and server settings.**
   - ✅ Mods: the Server mods folder (D-023) and start screen (D-024). Real check passed on the real world in session 4 (12 mods, set up by the user).
   - ✅ Settings, console, operators, restart (D-025–D-027): built and tested with fakes in session 4. A real check is next (see "Start here").
   - `client_mods_dir` (copying mods into Modrinth) was dropped: the user doesn't want client mods synced.

## Milestones
- [x] **M0–M4:** scaffolding, design, core library, server control, Play window, launchers, build (see DESIGN.md).
- [x] **M5: real runs.** All three hosts have hosted the real world.
  - Done: laptop host + real GitHub + real 26.3; the Tailscale path desktop → laptop; **a real authenticated join, with gameplay published to GitHub**.
  - Also done: the desktop as host, real two-machine hand-offs (desktop ↔ laptop, then laptop ↔ **MacBook** with both players, 2026-12-12).
  - Left: lock contention on real GitHub, the sleep blocker, and power-cut recovery on real hardware (see "Needs verification").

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
- **The friend's names**, to replace the placeholders in SETUP-mac.md: GitHub username and Tailscale login (the Java name is known: `_MrChippy_`), plus the user's own Tailscale login as the Users page shows it. Also confirm their Game Pass is PC Game Pass or Ultimate, which includes Java Edition. Prism tells: B4 stops if the account doesn't own Java Edition.
- Whether `pawapetie` should stay on the player list (the user's account is `payTVgamer`).
- How much RAM the desktop can give the server.
- ~~Whether to set up a separate tool clone for playing on the laptop~~ **Answered (D-034):** yes, on the new laptop (`C:\mc-handoff`).

## Known limitations (by design, for now)
- **GitHub's own storage can lag behind a trim:** dropped history is unreachable at once, but GitHub deletes it on its own schedule (undocumented). The size shown is what a fresh download weighs (D-030, D-033).
- **Older versions than the 5 save points exist only as snapshots on the user's laptop,** taken when the user asks. There's no automatic off-site copy of them.
- **Server mod and settings changes** apply only when the person who made them hosts (or restarts while hosting). If only the friend hosts for a while, the user's changes wait in the user's folder.
- **The console is on the host's window only.** On another computer, use in-game commands (every listed player is an operator).
- **Players' own mods** aren't managed: Minecraft names any missing mods when it refuses a join.
- **Corrupt git objects** aren't repaired automatically; the error is shown.
- **No history pruning:** repo size is logged and warned above 3 GB.
- **No mid-session checkpoints:** after a takeover, the absent host's session survives only as their local backup branch.
- **Deferred** (DESIGN.md §9): setup wizard, maintenance mode, offline play, save & shut down.
