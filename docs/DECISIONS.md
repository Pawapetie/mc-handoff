# Decision log

Newest at the bottom. Format: **ID: decision.** Context → choice → why → consequences.

---

**D-001 (2026-12-11): Self-host by "hand-off" between the players' own machines.**
- **Context:** The user wants full control and no cloud hosting. An always-on box at home is impossible, because the key card cuts the room's power. The friend's MacBook isn't always on either.
- **Choice:** Whoever plays hosts, and the world moves between the two machines.
- **Rejected:**
  - **Wake-on-LAN:** the desktop has no power when the user is out.
  - **Pi / mini PC:** nothing in the room stays powered.
  - **The friend always hosting:** the user also wants to host from the desktop.

**D-002 (2026-12-11): A private GitHub repo stores the world (instead of Syncthing).**
- **Context:** Syncthing only moves data while two peers are online at the same time, which rarely happens here.
- **Choice:** Store the world in a private GitHub repo, which is always online. Push/pull becomes check-in/check-out, the lock gets a real server-side compare-and-swap, and history doubles as backups.
- **Accepted trade-offs:**
  - GitHub is a third party (for storage only; the user accepted this).
  - GitHub size limits apply: files over 100 MiB are blocked, and repos should stay under ~1–5 GB.
  - No Git LFS: its quota runs out on repeated pulls, and its objects can't be deleted.

**D-003 (2026-12-11): The lock is a single-branch CAS push (`--force-with-lease=<ref>:<sha>`) with one commit per session, amended in place.**
- **Why:** It's one ref, so no `--atomic` dependency. The history stays one commit per session.
- **Rules:**
  - Never reuse a commit (avoids the ABA problem).
  - Record in-flight shas before pushing, and resolve outcomes only via `ls-remote`.
- **Origin:** A red-team review flagged the ABA problem and the ambiguous-push problem in the first draft; both are fixed here.

**D-004 (2026-12-11): The tool is Java 25 + Swing, with zero external dependencies.**
- **Why:** Java 25 is already required by MC 26.3, so there is nothing extra to install. One codebase covers both OSes, and Swing gives a real window.
- **The window can intercept close**, so the server is always stopped and saved properly. A console window that gets closed would kill the server.
- **Build** uses plain `javac` + `jar` scripts, and tests use a tiny in-repo runner.

**D-005 (2026-12-11): Server control is via RCON (random password per session), and stdout goes to a log file.**
- **Why:** Stdin/stdout pipes don't survive a tool crash, and a full pipe can block the server. With RCON, a restarted tool can **reattach** to a running server, and `list` gives reliable player counts.
- **Risk accepted:** RCON listens on all interfaces. Mitigations:
  - the password is long, random and changes every session;
  - the Windows firewall rule opens only 25565, and only from the tailnet.

**D-006 (2026-12-11): Tailscale for joining. The friend is invited into the user's tailnet and restricted by grants to `tag:mc-host` on `tcp:25565`.** *The tag part is superseded by D-028 (2026-12-12): the grant targets the user's devices, with no tags.*
- **Why:** No port forwarding is needed, and it works whatever the condo ISP's NAT does.
- **Least privilege:** The friend can't reach the user's other devices.

**D-007 (2026-12-11): GitHub authentication uses SSH keys.**
- **Why:** Nothing extra to install, and they never prompt. Git runs with `BatchMode=yes` and `StrictHostKeyChecking=accept-new`.

**D-008 (2026-12-11): The user creates the GitHub repos on github.com.**
- **Repos:** `mc-handoff` (tool) and `mc-world` (world). `mc-world-test` is used for the M5 checks.
- **World repo rule:** no branch protection or rulesets.

**D-009 (2026-12-11): Deferred from the PoC: history pruning, live mid-session checkpoints, the setup wizard, maintenance mode and offline play.** *History pruning: superseded by D-030 (2026-12-13), the history trim.*
- **Why:** These are the riskiest parts, or not needed to prove the Play flow.
  - **Pruning** doesn't promptly shrink GitHub storage.
  - **Checkpoints** run into MC-217729 (save-off doesn't stop autosave).

**D-010 (2026-12-11): After a power cut, a recovered world is published only after Minecraft has loaded it and stopped cleanly ("Continue playing").**
- **Why:** This avoids writing our own NBT/region validator, and Minecraft's own load is the best integrity check.

**D-011 (2026-12-11): One mod list (`pack/mods`) is shipped to both server and client, with exclude lists.** *Superseded by D-023 (2026-12-12): `pack/mods` is the server's list only.*
- **Why:** Fabric Loader already skips mods for the other side. Routing on the `environment` field ourselves would be extra code for little gain.

**D-012 (2026-12-11): The self-fencing warning is a banner in the Play window, not a modal dialog.**
- **Why:** While hosting, the player is in the game window, so a modal dialog wouldn't be seen sooner, and it would block the controller. The real protection is the lease: a stale host's next push fails, and the tool then stops the server and keeps a backup branch.

**D-013 (2026-12-11): Resuming a session (Continue after a power cut, or re-attaching to a running server) pushes a heartbeat before starting anything.**
- **Why:** The lock may be hours old. A friend may be about to take over, or may already have done so. Checking first means we never start a server on a session we've already lost.

**D-014 (2026-12-11): The Windows launcher runs a copy of the jar (`%LOCALAPPDATA%\mc-handoff\mc-handoff-run.jar`).**
- **Why:** Windows locks a running jar, so `git pull` on the tool repo would fail half-way while a Play window is open. On macOS the jar runs in place, because replacing an open file is safe there.

**D-015 (2026-12-11): Optional per-machine `join_address` (in `state/local.properties`) overrides the auto-detected Tailscale IPv4.**
- **Why:** It allows a MagicDNS name, or a fixed address if the 100.x detection picks the wrong interface. Tests also use it to point at a loopback FakeServer.

**D-016 (2026-12-11): Port checks and the test FakeServer bind to loopback only.**
- **Why:** A Java process that listens on a real interface makes Windows Firewall show a prompt. The real Minecraft server still listens normally, and its firewall rule is part of the setup.

**D-017 (2026-12-12): On 26.3, "Thread RCON Listener stopped" is the "world saved" marker for the kill-after-save timer.**
- **Why:** The first real run showed that 26.3 doesn't print "All dimensions are saved". The RCON listener is stopped only after the whole stop routine (save, then close the levels) has finished, and RCON is always enabled by the tool.

**D-018 (2026-12-12): `online-mode=true` stays pinned. Every player needs a purchased Minecraft Java account.**
- **Context:** The friend doesn't have a purchased account, and the user asked whether the server could let him join anyway. Claude declined to set the tool up to run without account checks.
- **Why:** Turning off account checks is how unlicensed copies are played. It would also remove identity checks, so anyone who can reach the server could join under any name, including the owner's, and the whitelist would only check names.
- **Consequence:** The friend needs his own Java account before he can join or host. Nothing else in the design changes; he's added via `players=` in `pack.properties`.

**D-019 (2026-12-12): The user's Lenovo laptop is a third real host, as well as the dev machine.**
- **Context:** The user wants to host on the laptop and play on the desktop, so the desktop's resources go to the game.
- **What changes:**
  - Nothing in the lock protocol, which was never limited to two machines: each machine has its own `machine_id` and SSH key.
  - The laptop gets the Tailscale-only firewall rule. (It was also to get `tag:mc-host`; D-028 dropped the tags.)
  - Its `local.properties` is used for real hosting: no test overrides once the real world exists. Manual tests against `mc-world-test` then use a separate data folder (`-Dhandoff.dataDir=…`) so they never share a clone with the real world.
- **Clients:** the user launches with the **Modrinth App** (Play can't start it: it hosts or joins and shows the address). The friend uses **Prism**, signed in with a PC Game Pass Microsoft account (a real Java licence, so D-018 holds).
- **Risk noted (the user chose not to add a desktop-side "safe to leave" display, 2026-12-12):** when the laptop hosts and the user plays on the desktop, "Safe to leave" appears on the laptop, not the desktop. Pulling the key card before it does leaves the laptop on battery with no router: the upload waits, and the lock goes stale after 15 min.

**D-020 (2026-12-12): Players are added with an `add-player NAME` command, only while the world is FREE, as one lease-pushed commit that changes only `pack.properties`. No journal.**
- **Context:** Claude added `payTVgamer` by hand. The first commit, built from a `--no-checkout` clone, deleted the whole world on GitHub for about 2 minutes (see STATUS, 2026-12-12).
- **Why:**
  - The tree is built from the remote tip with exactly one file replaced (`commitWithFile`, the same path lock commits use), so nothing else can change.
  - FREE only: a commit on top of a live session would invalidate the host's lease and stop their server.
  - **No journal:** the journal describes a session, and recovery would mistake an add-player entry for one. Nothing local depends on the outcome (local refs and working tree are untouched), and re-running is idempotent, so an unknown outcome is resolved by running it again. `ls-remote` still decides every failed push.
- **Not done:** `remove-player`. Removing a name from `players=` wouldn't take it off the server's `whitelist.json` (the host only adds). That would need a whitelist sync; build it when needed.

**D-021 (2026-12-12): A world commit missing `lock.properties` or `pack.properties` is "damaged". The tool never resets to it, builds on it or reads its lock.**
- **Context:** `LockInfo.parse(null)` yields FREE. During the 2-minute broken window of 2026-12-12, Play would have:
  - reset the local copy to a near-empty tree;
  - taken the lock;
  - failed to start (no server launcher) and released.
  
  A damaged tip that still had the launcher could have started and published a fresh empty world.
- **Choice:**
  - `WorldRepo.requireIntact` is checked right after fetching, in recovery (before any case is chosen, so no backup or reset and the journal is kept), in Decide, and in `add-player`.
  - `resetHardClean` checks it too, which covers every other path (lock lost mid-session, join).
  - The window says "The shared world on GitHub looks damaged" and that nothing was changed or uploaded.
  - `status` prints DAMAGED.
- **Why not auto-repair:** guessing which earlier commit is "right" could throw away someone's session. Repair is a deliberate, by-hand job: restore the last good tree as a fresh commit with a lease push, as on 2026-12-12.
- **Only the two files are checked.** A missing server launcher already fails safely ("server didn't start", world released unchanged), and the world folder is a black box.

**D-022 (2026-12-12): Play refuses a world clone whose `origin` isn't `world_repo_url`. Switching worlds means renaming the old `world` folder (not editing the URL alone). The real world is `mc-world`.**
- **Context:** going from `mc-world-test` to `mc-world`. Play only cloned when no `world` folder existed. With the URL changed but the old clone still there, it would have quietly kept hosting the test world.
- **Choice:**
  - `PlayController.requireSameWorld()` runs before anything touches an existing clone. `add-player` returns WRONG_WORLD, and `status` warns.
  - The URLs are compared ignoring case, slashes, spaces and a trailing `.git`.
  - The message says to rename the folder, or to ask for help if an unfinished session from the old world exists.
  - There's no automatic switch: moving a folder that may hold an unpublished session is a deliberate, one-time step.
- **Switch done 2026-12-12:**
  - `config/shared.properties` `world_repo_url=git@github.com:Pawapetie/mc-world.git`.
  - Laptop: the whole old data folder was moved to `~/MinecraftHandoff-test`, which keeps its `mc-world-test` override. Manual tests use `-Dhandoff.dataDir=…\MinecraftHandoff-test` there (D-019). The new `~/MinecraftHandoff` has `machine_name=Laptop`, `server_xmx=4G` and a new machine_id.
  - Desktop: the user runs the one-time block in `docs/SETUP-desktop.md` (renames `world` to `world-test-old` and drops its `world_repo_url` line).
- **World settings (user, 2026-12-12):** random seed, survival, **hard** difficulty. `world-template/server/server.base.properties` now defaults to `difficulty=hard`. `mc-world`'s initial commit is `51717cd`.
- **Players:** `init-world --players payTVgamer` only. `pawapetie` was left out because the user hasn't said whether to keep it: adding later is one command, removing isn't built (D-020).

**D-023 (2026-12-12): Server mods are changed by drag and drop in a "Server mods" folder that holds the full list. Changes are applied only when hosting, after a confirmation, and are kept only if the server starts with them. Client mods are never synced.**
- **Context:** the user wants mods managed without commands ("installing mods these days is a matter of drag-and-drop") and without hand-editing the world repo. They said syncing clients is a bad idea, because client and server mods differ.
- **Choice (the user picked each option, 2026-12-12):**
  - **A full-list folder**, `~/MinecraftHandoff/server-mods/`, not a drop-box that empties itself. Adding, updating and removing all work by dragging and deleting files, like any mods folder.
  - **Three-way sync** against `state/server-mods.synced`: untouched files follow the shared list, the player's changes stay pending (DESIGN §3.1). A missing folder or snapshot never reads as removals.
  - **Applied only by a host**, between the reset to the tip and the acquire, after a confirmation that lists the changes and warns. They're copied into `pack/mods` once the lock is ours, and reach GitHub only with the session's final publish. So the session commit is the one path that changes mods, with no new kind of write to the world repo.
  - **Checks:** certain problems stop the changes (not a mod, Forge/Quilt, client-only, over 95 MB, two versions of one mod). Version and dependency checks only warn, because our predicate parsing may be wrong: a mod that really can't load makes the server fail to start, which releases the world unchanged and keeps the change pending. A new file with the mod id of an untouched shared file replaces it (update by dropping in the new version).
  - **No client sync.** Play no longer copies `pack/mods` into the Prism instance (the user chose to stop it). `client_exclude` is no longer read. Prism still launches and joins.
- **Why not commands, or a Modrinth lookup:** the user rejected commands. A download feature can come later on top of the folder (it would just put files there).
- **Not done:** Minecraft / Fabric Loader version upgrades; telling exactly which mods players need on their side (a jar's `environment: "*"` doesn't say), so the dialog gives a general reminder.

**D-024 (2026-12-12): The Play window opens on a start screen (Play, Server mods), and also accepts `.jar` files dropped onto it.**
- **Context:** Play used to start the moment its window opened, which left no moment to change mods first.
- **Choice (the user, 2026-12-12):** the window waits on a start screen with **Play** and **Server mods**, plus a line with the number of mod changes waiting. That costs one extra click per Play. Each press runs a fresh controller, so after a run the window offers **Play again** as well as **Close**. Dropped `.jar` files are copied (never moved) into the Server mods folder; other files are skipped.
- **Consequence:** an unfinished session (not uploaded, or a power cut) is no longer resumed as soon as Play opens; the start screen says so, and pressing Play resumes it.


**D-025 (2026-12-12): The host's Play window has a server console: the live server log plus a command box that sends commands over RCON. `stop` typed there means "Stop & save now".**
- **Context:** the user: "there is no console or config file in which I can interact with the server at all, which is extremely crucial."
- **Choice (the user picked "host window + op"):**
  - The console is a panel in the Play window of the computer that hosts. The server's output already goes to a log file the tool tails, so it's shown there; commands use the RCON connection the tool already holds.
  - Commands work only while hosting. A leading `/` is optional, replies are shown without colour codes, and each command is written to the tool log.
  - `stop` is intercepted and runs the normal stop and publish, so the world is never left saved but not uploaded.
- **Not done:** a console in the joiner's window. RCON isn't encrypted, and the friend's Tailscale grant only reaches `tcp:25565`; players on another computer use in-game commands instead (D-026).

**D-026 (2026-12-12): Every name on the world's player list is a server operator, applied each time the server starts.**
- **Context:** the user often hosts on the laptop and plays on the desktop, so the host's console isn't where they sit.
- **Choice (the user picked "everyone on the list"):** after `whitelist add`, the host runs RCON `op` for each listed name missing from `ops.json`. `ops.json` is already tracked, so it's shared with the world.
- **Consequence:** a `deop` lasts only until the next start. Taking operator rights away for good would need a separate setting; build it when wanted.

**D-027 (2026-12-12): Server settings are changed in a "Server settings" folder (`server.properties` + the mods' `config/`), applied like server mods, with a **Restart server** button that applies waiting changes mid-session.**
- **Context:** the same request as D-025; settings (`server.base.properties`) could only be changed by editing the world copy while hosting.
- **Choice (the user picked "Settings folder" with restart):**
  - `~/MinecraftHandoff/server-settings/` mirrors `server/server.base.properties` (shown as `server.properties`) and `server/config/**`, with the same three-way sync as server mods (generalised into `SyncedFolder`), the same confirmation, and the same rule: changes are kept only if the server starts with them, and reach GitHub with the session's publish.
  - **Restart server** checks both folders, asks, stops the server, applies, and starts again under the same lock. A start that fails is undone (the touched files are copied first) and the server starts as before.
  - **Snapshots never move mid-session.** "Waiting" during a session is computed against the world copy without writing (`pendingAgainst`), so a lost or discarded session leaves its changes pending in the folders rather than silently dropping them.
  - The tool's **managed settings** can't be changed there (online-mode per D-018, whitelist, port, RCON), and `level-name` joins them: only `server/world/` is saved, so another name would play a world that is never uploaded. Values Minecraft can't read are refused for the keys we know; unknown keys pass.
- **Why a folder, not a form:** it covers every setting and every mod's config without the tool knowing them, and matches the drag-and-drop folder the user chose for mods (D-023).

**D-028 (2026-12-12): The friend's Tailscale access is limited by account, not by tags: the friend may reach `tcp:25565` on the user's devices, and nothing else.**
- **Context:** D-006 planned to tag the desktop and laptop `tag:mc-host`. In Tailscale, a tagged device loses its user identity, so traffic *from* the tagged desktop or laptop would no longer match rules written for the user. It would then need extra rules to reach the other host and the friend's Mac when the Mac hosts, and tagging also turns off key expiry on those devices.
- **Choice (the user picked it, 2026-12-12):** three grants and no tags. The user reaches everything; the friend reaches only `tcp:25565` on the user's devices; everyone reaches their own devices. The policy's `tests` pin this down: the friend is accepted on 25565 and denied on 22, 445 and RCON's 25575. The text is in [SETUP-mac.md](SETUP-mac.md) step A3.
- **Why it's enough:** only a hosting Minecraft server listens on 25565, so "25565 on any of the user's devices" gives the friend the same reach as "25565 on tagged hosts". The user's own devices, their phone included, need no changes.
- **Not verified:** the grant syntax was written from memory. Tailscale's docs couldn't be fetched from this session, and the policy editor validates on save.

**D-029 (2026-12-12): The friend's Mac starts on the real world, with no test-world phase.**
- **Context:** the desktop practised on `mc-world-test` first. Play.app and Prism auto-launch have never run on a Mac.
- **Choice (the user picked it, 2026-12-12):** fewer steps for the friend. The guide's hand-off test (Mac hosts, then the user hosts, then the Mac hosts with the user joining) runs on `mc-world`.
- **Risk accepted:** a Mac-only bug could keep the real world reserved until it goes stale (15 min) or block the friend until it's fixed. Lease pushes and the damaged-world guard (D-021) still protect the world's history.

**D-030 (2026-12-13): After every publish, the world's history on GitHub keeps only the newest 5 save points ("history trim"). A new repo is the last resort.**
- **Context:** every session commits new copies of the region files it touched, and nothing was ever dropped (D-009). On 2026-12-13 `mc-world` was a 191.7 MiB download after 25 commits; one 5.5-hour exploring session added 86.6 MiB, and region files were 93% of the history. GitHub's docs: "ideally less than 1 GB, and less than 5 GB is strongly recommended", 10 GB on disk a recommended maximum, no hard block; they give no timeline for deleting unreachable data after a history rewrite.
- **Choice (the user, 2026-12-13):** keep 5 sessions; trim automatically at every session end; the friend never deals with it; a new repo only as the last resort ("moving repos can be a lot of work, especially with multiple machines").
  - **Save point** = consecutive commits with the same `server/` and `pack/` trees, so heartbeats, released sessions and `add-player` never cost one.
  - The kept commits are re-created with only their parent changed (byte-exact otherwise) and pushed as one lease push expecting the commit just published.
  - **Only the rebuilt commits are uploaded** (corrected 2026-12-13, see below): before each trim the computer repacks its copy with a reachability bitmap, and the trim refuses a push that would carry more than the commits.
  - Journal-free, like `add-player` (D-020): both histories hold the same world, so an unknown outcome is left for the next session's trim. It never fails the session, and runs before "Safe to leave".
  - Every computer's copy is cleaned up too: Play's "Tidying up…" also runs when 100 MB is loose or no longer referenced (DESIGN §5.2 step 1).
- **Why the lock rules hold:** it only follows this computer's own FREE publish, with a lease on it; `main` never returns to an old sha (the new tip has the just-published tree on a never-seen parent chain); other computers already fetch with `+main` and reset to the tip, and back up only working-tree changes, so no spurious backup branches (DESIGN §4.6).
- **Corrected for the user:** a trim doesn't overwrite anything. It drops the older history from `main`; GitHub frees the dropped data on its own schedule, which may lag behind what the tool shows.
- **Setting:** `history_keep_sessions` in `config/shared.properties` (0 switches it off).
- **Found on the first real trim (2026-12-13):** without help, git sent every file of the kept save points again: 175 MiB in 43 s on the laptop, because git chooses what to push by commit ancestry, and the rebuilt chain shares none with GitHub's. My earlier "only a few hundred bytes" was wrong, and local tests couldn't show it. With a bitmapped pack that includes GitHub's tip, git sees exactly what GitHub has: 498 bytes for the same push. A repack costs 1–7 s at session end and also clears the previous trim's leftovers. A regression test checks that GitHub receives no tree or blob.

**D-031 (2026-12-13): Snapshots are taken on demand ("Claude, take a snapshot") with a `snapshot` command, kept on the user's laptop, and never deleted by the tool.**
- **Context:** with only 5 save points on GitHub (D-030), older versions need another home. The user: "a snapshot every now and then kept on my laptop. I will ask you to do it"; budget 10 GB.
- **Choice:** `snapshot` writes `~/MinecraftHandoff/snapshots/world-<UTC>Z-<sha>.bundle`: a git bundle of a **parentless copy** of the newest FREE commit (exactly one world state, ~ the world's own size; same tree, author, dates and message). It's read-only for the world repo, works while someone plays (it takes the version before their session), and refuses while Play runs on the same computer. Above `snapshot_budget_gb` (10) it warns; deleting old snapshots is the user's call.
- **Why a bundle:** git verifies it (`bundle verify`), it's compact (packed, with deltas), and `restore` can read it straight back into a commit.

**D-032 (2026-12-13): Rolling back is done with a `restore` command (the user picked "build it now"). It keeps today's player list and does nothing without `--yes`.**
- **Context:** CLAUDE.md forbids hand-editing the world repo (a hand edit deleted the world for 2 minutes on 2026-12-12), so a rollback needs a tested command before it's needed in an emergency.
- **Choice:** `restore` lists the save points and snapshot files; `restore <snapshot file | save point sha>` shows what it would replace; `--yes` does it. Only while the world is FREE. One fresh commit on top of the current version: the old version's files, but today's `lock.properties` and today's `players=` line, so nobody added since is locked out, and the replaced version stays a save point (a restore can be undone). Decided from `ls-remote`, up to 3 attempts, journal-free; an already-restored world is recognised and nothing is pushed twice.
- **Mods and settings** come back with the old version and the players' folders follow by their three-way sync (D-023, D-027).

**D-033 (2026-12-13): The world's size on GitHub is measured on every computer but shown only on the user's (`show_storage=true`), with a warning at 1 GB.**
- **Context:** the user: aim for under 1 GB, warn at 1 GB, show it in the Play window, but "my friend should never have to deal with it". The only earlier warning was a log line at 3 GB of the *local* copy.
- **Measure:** `git rev-list --objects --disk-usage refs/remotes/origin/main`. On a fresh clone it equals the download from GitHub exactly (191.7 MiB measured on 2026-12-13) and takes 0.2 s; loose objects make it read a little high. It can't see data GitHub hasn't freed yet (D-030).
- **Where:** Play measures it after its first fetch and after each trim, and writes `state/world-size.properties`; the start screen reads only that file (no git beside a running session). With `show_storage=true` in `local.properties` it shows "World on GitHub: about … of 1 GB · N save points", in orange at `world_size_warn_mb` (1024) or above. `status` prints the size and the save points.
- **Setup:** the user's laptop and desktop each get `show_storage=true`; the friend's Mac gets nothing.

**D-034 (2026-12-15): A new laptop replaces the Lenovo as Host C and the dev machine. It keeps the name `Laptop` but gets its own `machine_id` and SSH key, and Play there runs from a separate tool copy, `C:\mc-handoff`.**
- **Context:** the Lenovo laptop has to be returned within 1–2 weeks. The user wants the new laptop to keep "full control": hosting, the console, `add-player`, `snapshot`, `restore`, the size line, dev work and pushing the tool. The user doesn't want to place files by hand. Claude on the old laptop packs everything into one zip (`mc-migration.zip`), and its `CLAUDE.md` tells Claude on the new laptop what to do with each item.
- **Choices (the user, 2026-12-15):**
  - **A new SSH key** on the new laptop. The old laptop's key ("mc-handoff laptop", `SHA256:jdf4fAL0…`) is deleted from GitHub when it's retired.
  - **The name stays `Laptop`**, so nothing looks different to the friend.
  - **A fresh `machine_id`, never copied.** The lock tells hosts apart by ID: `Decider` treats a lock held by its own ID as its own crash (`RECOVER_SELF`), so two machines sharing one could take over each other's live session. With different IDs, both laptops can safely exist in the overlap; the lock keeps them apart like any two hosts.
  - **Play runs from `C:\mc-handoff`** (like the desktop), and dev work stays in `C:\Pi\Claude Projects\Minecraft_Server`. On the old laptop Play ran the dev folder's jar, so every build went live (session 7, 2026-12-13). Now a tool change reaches the new laptop's Play only through a pushed commit, as on the other two hosts. This answers session 7's open question.
  - **Brought over:** the snapshots (the only copies of world versions older than the 5 save points, D-031), Claude's project memory and chats, and the old logs (into `state/logs/old-laptop/`). **Not brought over:** the test-world folder (`MinecraftHandoff-test`), which can be recreated from `mc-world-test` when it's needed. The world clone, the Server mods and the Server settings come fresh from GitHub on the first Play.
- **Retiring the old laptop:** only after the new laptop has hosted and published a real session. Delete its GitHub key, remove `babel` from the tailnet, check that no session is unfinished and that the lock isn't held by its ID (`542f9c6d-…`), then delete its project data (asking first).
- **Unchanged:** the Tailscale grants (D-028) name the user's login, not devices, so the friend can reach the new laptop's port 25565 without any policy change.
- **Outcome (2026-12-15, session 9):** the new laptop (ASUS Vivobook, Tailscale `vivobook`) was set up from the package. Its first real session, hosted there with `payTVgamer` joining from the desktop, was published as `4a361e1` under its fresh ID `0555285d-…`. The old ID never appeared on it. In the tailnet the old laptop shows as `ideapad` (same `100.83.7.41`), not `babel`; that's the device to remove.
