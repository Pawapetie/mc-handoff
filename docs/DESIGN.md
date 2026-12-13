# System design: Minecraft world hand-off

> Status: v1, the PoC design. Behaviour described here is the spec; code in `tool/` must match it.
> The reasons behind each choice are in `DECISIONS.md`.

## 1. Problem

| Fact | Consequence |
|---|---|
| The user's Windows desktop loses **all power** (router included) when the key card is pulled | It can't be an always-on server, and no other device in that room can be one either |
| The friend's MacBook is often asleep or away | It can't be the always-on node either |
| The user's laptop (also the dev machine) can host while the user plays on the desktop (D-019) | Any number of hosts; nothing assumes exactly two machines |
| Both want the **same modded world** (Java 26.3, Fabric) | The world must move between machines, and only one may host at a time |
| No cloud *hosting* | A private GitHub repo is accepted as **storage only** |

**Idea:** the world lives in a private GitHub repo, which is always online. Whoever plays **checks the world out**, hosts it locally, and **checks it back in**. A lock stored in the same repo makes sure there is only ever one host. The **Play** button automates all of it.

## 2. Pieces

```
            ┌───────────────────────── GitHub (private) ─────────────────────────┐
            │  mc-handoff  (tool repo: code, docs, launchers, release jar)        │
            │  mc-world    (world repo: lock.properties + pack + server + world)  │
            └──────────▲──────────────────────────────────────▲──────────────────┘
                 git pull (tool)                         git pull (tool)
                 fetch/push (world, SSH)                 fetch/push (world, SSH)
                       │                                        │
  ┌──────────── Windows desktop (user) ───────┐   ┌──────── MacBook Pro (friend) ────────┐
  │ Play.cmd → mc-handoff.jar (Swing window)  │   │ Play.app → mc-handoff.jar (Swing)    │
  │ ~/MinecraftHandoff/world  (git clone)     │   │ ~/MinecraftHandoff/world             │
  │   server/  ← Fabric server runs here      │   │   server/                            │
  │ ~/MinecraftHandoff/state  (journal, cfg)  │   │ ~/MinecraftHandoff/state             │
  │ Prism Launcher instance (client)          │   │ Prism Launcher instance (client)     │
  └──────────────────────┬────────────────────┘   └───────────────────┬──────────────────┘
                         └──────── Tailscale (100.x), tcp:25565 ────────┘
```
The user's **laptop** is a third host, set up like the desktop (D-019). Clients: Modrinth App on the user's machines (no auto-launch: Play shows the address), Prism on the friend's Mac.

- **Tool repo (`mc-handoff`).** This folder. Each player clones it once.
  - The launcher runs `git pull --ff-only` on the tool repo **before** starting the JVM, so the tool updates itself without "file in use" problems.
  - `config/shared.properties` holds the world repo URL and shared defaults.
- **World repo (`mc-world`).** Written **only by the tool**.
  - It has a single branch, `main`, and **must not have branch protection or rulesets**, because the tool needs leased force pushes.
- **Per-machine data:** `~/MinecraftHandoff/`.
  - `world/` is the world repo clone, and the server runs in `world/server/`.
  - `state/` holds `local.properties` (machine ID and name, RAM, Prism paths, EULA flag, `show_storage`), `session.journal`, `server-mods.synced` (§3.1), `server-settings.synced` (§3.2), `world-size.properties` (§5.2 step 8), logs and the `tmp/` indexes.
  - `server-mods/` is the player's **Server mods folder** (§3.1), and `server-settings/` their **Server settings folder** (§3.2).
  - `snapshots/` holds the snapshot files `snapshot` writes (§3.3); in practice only on the user's laptop (D-031).
  - The tool **refuses** to run if this path is inside OneDrive or iCloud, because those sync clients would fight git over the files.
- **Tailscale.** Players join each other over the tailnet. The host's 100.x address is found with Java `NetworkInterface` (range 100.64.0.0/10) and published in the lock, so the other player can join automatically.
  - Access policy: the friend is invited and restricted by **grants**, so they can only reach `tag:mc-host` on `tcp:25565` (see §11).

## 3. World repo layout

```
lock.properties              who is hosting (see §4)
pack.properties              mc_version, fabric_loader, java_min, protocol, tool_min_version, server_exclude, players
.gitattributes               "* -text"   → no line-ending conversion, everything byte-exact
.gitignore                   allowlist for server/ (below)
pack/mods/*.jar              the server's mod list (copied to server/mods; changed only via the Server mods folder, §3.1)
server/fabric-server-launch.jar
server/server.base.properties   shared settings (changed via the Server settings folder, §3.2); the tool GENERATES server/server.properties from it
server/whitelist.json, ops.json, banned-*.json
server/config/               Fabric mod configs (changed via the Server settings folder, §3.2)
server/world/...             whatever Minecraft writes: treated as a black box
```

**`.gitignore` is an allowlist** for `server/`. Everything is ignored except `world/`, `server.base.properties`, the JSON lists, `config/` and the launcher jar. `world/session.lock` is also ignored. This keeps logs, crash reports, libraries, mod caches and the generated `server.properties` out of git.

**Generated `server.properties`:** the base settings plus the **managed settings** (`ServerFiles.managedSettings`):
- pinned values: `online-mode=true`, `white-list=true`, `enforce-whitelist=true`, `sync-chunk-writes=true`, `server-port`, and `level-name=world` (only `server/world/` is saved with the world, so another name would play a world that is never uploaded);
- `enable-rcon=true`, `rcon.port`, and a **random per-session `rcon.password`**, with `broadcast-rcon-to-ops=false`.

**Whitelist and operators (D-026):** `pack.properties` `players=` lists the Minecraft usernames. Each time the server is ready (also after a restart), the tool runs RCON `whitelist add` for every listed name not yet in `whitelist.json`, and `op` for every listed name not yet in `ops.json` (case-insensitive), so the server resolves the real account UUIDs. Every listed player is therefore an operator; a `deop` lasts until the next start. To let a new player in, run **`add-player NAME`** (below); the next host adds them. Never edit the world repo by hand.

**`add-player NAME`** (D-020) is one of the two writes to the world repo outside a session (the other is `restore`, §3.3). It works like this:
1. Refuse if Play is running on this computer (instance lock), if the name isn't a valid Java username (3–16 `A–Z a–z 0–9 _`), or if this computer has no clone yet.
2. Fetch, then read `lock.properties` and `pack.properties` at the remote tip. Refuse if either is missing, or if the world needs a newer tool.
3. If the name is already listed (case-insensitive), do nothing and report success.
4. If the lock isn't FREE, refuse: a commit on top of a session would make that host's next heartbeat lease fail and stop their server. If the holder is this machine: "Press Play to finish it first".
5. Build **one fresh commit**: the tip's tree with only `pack.properties` replaced (temporary index; the local index and working tree are untouched). Only the `players=` line changes; every other line stays byte for byte.
6. Lease-push it, expecting the tip, then decide from `ls-remote` only:
   - **ours** → done;
   - **still the tip** → the push itself failed (error shown);
   - **something else** → someone moved the world: start again from step 2, up to 3 times;
   - **unreachable** → "couldn't check; run it again" (safe, because of step 3).

**Per-machine overrides:** any key from `config/shared.properties` may also be set in a machine's `state/local.properties`, which wins. This is for testing only (e.g. the dev laptop points `world_repo_url` at `mc-world-test` and shortens `first_join_grace_min`); the lock thresholds must stay the same on all real machines. Once the real world exists, a machine that is also a real host (the laptop) runs such tests in a separate data folder (`-Dhandoff.dataDir=…`), never by pointing its real clone at another repo.

### 3.1 Server mods (D-023)
`pack/mods` holds the **server's** mods only. Before each start the host copies it to `server/mods` (minus `server_exclude`). It is **never copied into a player's game**: client mods and server mods differ, and each player installs their own (mods that add blocks, items or creatures go in both places). The old `client_exclude` key is ignored.

**The Server mods folder** (`~/MinecraftHandoff/server-mods/`) is how players change that list. It's a normal folder holding the full list: drag a `.jar` in to add a mod, drop in a new version to update one, delete a `.jar` to remove one. The Play window has a **Server mods** button that opens it, and `.jar` files dropped onto the window are copied into it (D-024). A `How this folder works.txt` file in it explains this.

**Three-way sync** (`SyncedFolder`, shared with §3.2). `state/server-mods.synced` records what the folder held after its last sync (SHA-256 per file). At every sync, against the world copy's `pack/mods` as checked out:
- a file the player **didn't touch** (folder = snapshot) follows the shared list: copied in, updated or deleted;
- a file the player **added, replaced or deleted** stays as it is, and is a **pending change** (folder ≠ shared list);
- the snapshot becomes the shared list. The folder is written first and the snapshot last, so an interrupted sync only leaves changes that already match the shared list, which aren't pending.
- **A missing folder, or a missing or unreadable snapshot, never reads as "every mod deleted".** The folder is refilled; without a snapshot, only files present in both count as synced, so extra files are additions and missing ones are copied in.

Syncs happen: before reserving the world (Host, below); when joining (so the folder shows what the host's server runs); and after "Safe to leave". **The snapshot never moves during a session:** if the session is lost or discarded, changes applied in it are still pending in the folder. During a session, "waiting" means *changed in the folder and not yet in the world copy* (`pendingAgainst`, which writes nothing): the window's counter and **Restart server** (§5.2 step 6) use it, so a change applied this session no longer counts. Opening the folder when it doesn't exist fills it from the world copy, but only when no session is running or unfinished.

**Applying changes (Host only).** After resetting to the remote tip and before acquiring the lock:
1. Sync; if nothing is pending, carry on.
2. Read each new or replaced jar's `fabric.mod.json` (no mod code is loaded) and build the plan:
   - **problems** stop the changes, all of them together: not a zip ("still downloading?"), not a mod, a Forge/NeoForge or Quilt mod, a client-only mod (`"environment": "client"`), over the 95 MB file limit, or two files with the same mod id;
   - **a new file with the same mod id as an untouched shared file is an update:** the old file is removed with it;
   - **warnings** are shown and the player decides: a definite mismatch with the world's Minecraft or Fabric Loader version (Fabric version predicates; anything unusual counts as "can't tell" and isn't shown), a required mod that isn't there (ids, `provides` and bundled jar-in-jar ids all count; `minecraft`, `java`, `fabricloader` and `mixinextras` are provided by the server itself), an unreadable `fabric.mod.json`, and, for removals, *"Removing a mod deletes its blocks, items and creatures from the world."*
3. Ask. With problems: **[Play without them] [Cancel]**. Otherwise a list (*Add / Update / Replace / Remove*) with the warnings: **[Apply and play] [Play without them] [Cancel]**. Cancel ends Play with nothing changed (the lock was never taken). "Play without them" hosts the shared list; the changes stay pending.
4. Once the lock is ours (Prepare), copy the confirmed changes into `pack/mods`, checking each copied file against the hash that was shown. If a file changed meanwhile, release the world unchanged and say "press Play again".
5. The changes are part of the session: **they reach GitHub only with the final publish**, after the server ran with them. If the server doesn't start, the world is released unchanged, the message names the session's mod changes as the likely cause, and they stay pending in the folder. Joining never applies changes; the joiner is told they wait for their next hosted session.

### 3.2 Server settings (D-027)
**The Server settings folder** (`~/MinecraftHandoff/server-settings/`) works like the Server mods folder (§3.1: same three-way sync, snapshot `state/server-settings.synced`, applied only by a host after a confirmation, kept only if the server starts with the changes, published with the session). It holds:
- `server.properties` ↔ the world's `server/server.base.properties` (the player sees and edits it under Minecraft's usual name);
- `config/**` ↔ the world's `server/config/**`, the mods' own settings files, nested folders included. A mod writes its file the first time the server runs with it; since the server's writes count as the world's side, untouched files follow them, so the file appears in the folder after that session.

Details:
- **Not synced:** editor and system leftovers (`.*`, `*~`, `*.bak`, `*.tmp`, `*.swp`, `Thumbs.db`, `desktop.ini`) and the `How this folder works.txt` file.
- **`server.properties` can't be deleted:** a missing one is copied back from the world and isn't a change.
- **Folders the sync leaves empty** are removed from the player's folder (never from the world copy).
- **Checks** (`SettingsPlan`): `server.properties` is read the way Minecraft reads it (`java.util.Properties`, UTF-8 or Latin-1) on both sides, and the confirmation lists each key (`view-distance: 10 → 12`, `pvp = false (new)`, `motd: removed`). Config files are listed as *Add / Change / Remove*.
  - **Problems** (stop the changes, like refused mods): changing a managed setting (§3) to anything but its pinned value (`online-mode` with the D-018 reason); a value Minecraft can't read for a known key (whole numbers with a range, e.g. `view-distance` 2–32; `true`/`false`; `difficulty` and `gamemode` names or 0–3); a file over the 95 MB limit.
  - **No effect, not listed:** deleting a managed line (the tool sets it anyway).
  - **Warnings:** world-generation keys (`level-seed`, `level-type`, `generator-settings`, `generate-structures`) only affect unexplored land; `hardcore=true`.
  - Unknown keys pass unchecked (newer Minecraft versions add settings).
- **Runtime commands vs settings:** `/difficulty` or `whitelist off` change only the running server; `server.properties` is regenerated from the base at every start. Game rules live in the world and persist.

### 3.3 Snapshots and restore (D-031, D-032)
The history on GitHub keeps only the newest save points (§4.6), so older versions of the world are kept as **snapshot files** on the user's laptop, taken when the user asks (Claude runs the command). Both commands refuse to run while a Play window is open on the same computer (instance lock), check that the clone is the configured world (D-022), fetch, and refuse a damaged tip (D-021).

**`snapshot`** is read-only for the world repo:
1. Pick the newest commit on `main`'s first-parent history whose lock is FREE: the latest saved world. While someone plays, that is the version before their session.
2. Write a **parentless copy** of that commit (same tree, author, dates and message; `HistoryTrim.withParent(raw, null)`), so the file holds exactly one world state and none of the history before it.
3. Point the temporary ref `refs/handoff/snapshot` at it, `git bundle create` into `snapshots/world-<UTC yyyyMMdd-HHmm>Z-<short sha>.bundle.tmp`, check with `bundle verify` / `list-heads` that the file holds that commit, move it into place, delete the ref.
4. Report the file, what it holds, and how full the folder is against `snapshot_budget_gb` (10). It warns above the budget and **never deletes** a snapshot. The same save point twice is a no-op.

**`restore [TARGET] [--yes]`**:
- Without a target it lists the save points on GitHub (§4.6) and the snapshot files here.
- **Target:** a snapshot file (a path, or a name in `snapshots/`: `bundle verify`, then fetched into `refs/handoff/restore`, deleted afterwards) or a commit on `main`'s first-parent history (at least 7 hex digits). It must be intact (D-021) and not need a newer tool.
- **The new commit** (built in a temporary index, `treeWithFiles`): the target's tree, except `lock.properties` (the tip's, so the lock stays FREE with its current `seq`) and `pack.properties`' `players=` line (the tip's, via `AddPlayer.withPlayers`, so nobody added since is locked out). Its parent is the tip, so the version it replaces stays a save point and a restore can be undone.
- **Without `--yes`** it only says what it would replace and that the player list stays; nothing is pushed. If the built tree equals the tip's, it says "already restored" and pushes nothing (so running it again is safe).
- **With `--yes`**, up to 3 attempts like `add-player`: refuse unless the lock is FREE (BUSY, or MY_SESSION on the holder's computer); lease-push expecting the tip; decide from `ls-remote` only: **ours** → done (and it says which version to restore to undo it); **still the tip** → the push failed; **something else** → re-read; **unreachable** → "run it again". No journal (D-020's reasoning: nothing local depends on it).
- Afterwards every computer's next Play resets to the restored version; the Server mods and Server settings folders follow by their three-way sync (§3.1, §3.2), and the next host whitelists and ops today's players (D-026).

**Git config on every world clone (set by the tool):**

| Setting | Why |
|---|---|
| `core.fsync=committed,index`, `core.fsyncMethod=batch` | A power cut must not leave empty objects or refs |
| `gc.auto=0`, `maintenance.auto=false` | No background repacking after "Safe to leave" |
| `core.logAllRefUpdates=false` | Amended session commits don't pile up in reflogs |
| `core.autocrlf=false`, `core.longpaths=true`, `core.compression=1` | Byte-exact files, long Windows paths, and no wasted CPU on data that's already compressed |

**Per-invocation settings:**
- `-c core.hooksPath=<empty dir>`, and LFS filters disabled;
- environment: `GIT_TERMINAL_PROMPT=0`, `GCM_INTERACTIVE=never`, `GIT_SSH_COMMAND=ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new`, `LC_ALL=C`;
- commit identity passed through `GIT_AUTHOR_*` / `GIT_COMMITTER_*`;
- network timeouts on every call.

## 4. Lock protocol

### 4.1 The primitive: a compare-and-swap push
Every write to the world repo is exactly this:
```
git push --porcelain origin <new>:refs/heads/main --force-with-lease=refs/heads/main:<expected>
```
Git's push protocol sends `<expected> <new> refs/heads/main`. The server updates the ref **only if it still equals `<expected>`**, so this is a true server-side compare-and-swap on a single ref. No multi-ref atomicity is needed.

**Invariant: never reuse a commit.** Every push carries a *fresh* commit, because the lock content holds `session_id`, `seq` and timestamps. If `main` could return to an old sha, a dead host's old lease would succeed again (the "ABA" problem).

### 4.2 `lock.properties`
```
protocol=1
state=FREE | HOSTING | SAVING
holder_id=<machine uuid>        holder_name=<display name>
session_id=<uuid>               seq=<increasing int>
since=<UTC>  heartbeat=<UTC>    join_address=<100.x.y.z:25565>
took_over_from=<name/session>   ended_at=<UTC>
```

### 4.3 One commit per session, amended in place

Let `T` be the FREE tip when a session starts. Every push during the session replaces the session commit. Its parent is always `T`, and the lease is always "the last sha I pushed". The history therefore ends up as **one commit per session**, which doubles as a list of save points.

```
history:  ... ── T(FREE) ── S(HOSTING) ⇢ S′(HOSTING, hb) ⇢ S″(SAVING) ⇢ F(FREE, new world)
                             └─────── each replaces the previous, parent stays T ───────┘
```

| Operation | New commit | Parent | Lease |
|---|---|---|---|
| **Acquire** | tree(T) with the lock set to HOSTING(me) | T | T |
| **Heartbeat** (every 60 s) | previous tree with only the lock blob replaced (built in a **temporary index**, so the world is never staged) | T | my last sha |
| **Saving** | the same, with `state=SAVING` (pushed just before the final upload) | T | my last sha |
| **Publish** | `git add -A` world + lock FREE | T | my last sha |
| **Takeover** | tree(X) with the lock set to HOSTING(me, `took_over_from`) | X = the stale tip | X |

### 4.4 Push outcomes: never guess
1. **Before pushing, write the new sha to `inflight` in the journal** (fsynced).
2. Push. **Exit code 0 means applied**: `last_pushed = new`, and `inflight` is cleared.
3. **Any other result** (non-zero exit, timeout, killed process) is resolved with `git ls-remote origin refs/heads/main`:
   - Remote ∈ `inflight` → **applied** (the earlier attempt actually landed).
   - Remote = `last_pushed` → **not applied**; it's safe to retry.
   - Anything else → **lock lost** (someone took over).
   - `ls-remote` itself fails → **unknown**: keep `inflight` and resolve before the next push.
4. Before any new push, an unresolved `inflight` is resolved first, so there is never more than one unresolved push.
5. **Once the final commit F has landed, no heartbeat is ever pushed over it** (that would re-lock a published world and later tempt a re-push of F). Heartbeats are also stopped before the final upload starts, so they never race it.

### 4.5 Staleness and self-fencing
- **Heartbeat age** = local clock − the remote `heartbeat` (negative ages clamp to 0; both OSes sync time).
  - **Online:** under 3 min.
  - **Not responding:** 3–15 min.
  - **Offline:** over 15 min.
- Takeover is **always possible but always confirmed**, and the dialog states the consequences.
- **Holder self-fencing:**
  - While heartbeats fail, the host sees a banner ("Can't reach GitHub right now, retrying"). After 10 min it turns into a warning: *"Your friend may think you're offline and take over. Anything after HH:MM could end up only as a backup."* (A banner, not a modal dialog: the player is usually in the game window anyway.)
  - A wall-clock gap between heartbeats (the machine slept) is logged. The next heartbeat runs within one interval (60 s) of waking; the monotonic clock may not advance during sleep (macOS), so it is not necessarily immediate. If its lease fails, the tool goes into the **lock-lost** flow: stop the server, keep the session as a local `backup/…` branch, explain.
- **Resuming a session** (recovery's Continue or re-attach) pushes a heartbeat **before** starting anything, because the lock may be hours old. If that heartbeat is LOST, the session goes to a backup branch; if GitHub is unreachable, nothing is started.

### 4.6 History trim (D-030)
Every session commits complete new copies of the region files it touched, so without a trim `main`'s history (and every clone) only grows. **After every publish that landed, the publishing computer keeps only the newest `history_keep_sessions` (5) save points on GitHub.** Older versions live on as snapshot files (§3.3).

- **Save point:** a run of consecutive first-parent commits with the same `server/` and `pack/` tree ids, i.e. the same world, mods and settings. Lock-only commits (a heartbeat on top of a session), a session released unchanged, a discard, and `add-player` don't start a new one, so they never push out a real restore point. `keepCount` (pure) keeps the commits of the newest 5 runs.
- **Rebuild:** each kept commit, oldest first, is written again from its raw object (`cat-file commit`) with only its `parent` line changed (the oldest gets none) and stored with `hash-object -t commit -w`. Tree, author, committer, dates and message stay byte for byte, so the rebuild is deterministic. A signature header would no longer match and is dropped (the tool never signs). It refuses a merge commit, a commit that isn't plain UTF-8, a rebuilt commit whose tree differs, or a push that would carry more than the rebuilt commits.
- **Upload only the commits:** GitHub already has every tree and blob, but git picks what to send by commit ancestry, and the rebuilt chain shares none with GitHub's, so a plain push re-sends every file of the kept save points (175 MiB on 2026-12-13, 43 s). A **reachability bitmap** lets git see exactly what GitHub has, but only if GitHub's tip is inside the bitmapped pack, and that tip is always the commit just published. So, before rebuilding, the trim runs `repack -a -d --write-bitmap-index` (6.5 s after a 5-hour session on the laptop, ~1.4 s when nothing is new). This also drops what the previous trim left on this computer. Then `rev-list --objects --use-bitmap-index <new tip> --not <published>` must list no more than the rebuilt commits; otherwise the trim stands back (SKIPPED) rather than re-upload the world. Measured on `mc-world-test`: 5 objects. Clones also get `repack.writeBitmaps=true`, so every tidy-up writes one too.
- **Push:** one lease push of the rebuilt tip, expecting the commit just published. **Journal-free**, like `add-player`, because both histories hold the same world: whatever happens, nothing is lost.
  - Exit 0, or `ls-remote` shows the rebuilt tip → **TRIMMED**: move `origin/main`, and `main` only if it still points at the published commit (`update-ref` with the old value). The tree is the same, so the index and working tree are untouched.
  - `ls-remote` still shows the published commit → **NOT_APPLIED**; something else (someone pressed Play in between) → **MOVED_ON**; `ls-remote` fails → **UNKNOWN**. All three are only logged: the next session's trim starts from scratch.
- **The lock rules still hold:**
  - It runs only right after this computer's own FREE publish, with a lease on that commit, so it can never land on top of a session: a host who acquired in between simply wins the race.
  - `main` never returns to an earlier sha (ABA): the new tip carries the just-published tree, which no earlier tip had, on a parent chain that never existed before.
  - Other computers need nothing new: they fetch with `+main`, the host path backs up only *working-tree* changes (`hasLocalChanges`), and `resetHardClean(tip)` moves them onto the new history without a backup branch. Older tool versions behave the same, so `tool_min_version` is unchanged.
  - An unfinished session whose base was rebuilt ends up exactly where a takeover already put it: "remote moved on" → `backup/<session>` (§6).
- **When GitHub frees the space:** the dropped commits become unreachable at once, but GitHub doesn't document when it deletes unreachable data, so its own storage may lag behind. Moving to a new repo, the only certain reset, is the user's last resort (D-030).
- **This computer's copy** shrinks through the clean-up in §5.2 step 1.

## 5. The Play button

### 5.1 State machine

```mermaid
stateDiagram-v2
    [*] --> StartScreen
    StartScreen --> Preflight: Play pressed
    Preflight --> Recovery: journal exists / unreadable / remote says HOSTING(me)
    Preflight --> Read: clean
    Recovery --> Hosting: reattach (server still alive)
    Recovery --> Starting: "Continue playing"
    Recovery --> Read: discarded / resolved / backed up
    Read --> Decide
    Decide --> ModChanges: FREE
    ModChanges --> Acquire: none / Apply / Play without them (mods, then settings)
    ModChanges --> [*]: Cancel (nothing changed)
    Decide --> Join: HOSTING(other), online, port reachable
    Decide --> Wait: SAVING(other) / server starting
    Decide --> TakeoverDialog: HOSTING(other), not responding / offline
    TakeoverDialog --> ModChanges: Take over
    TakeoverDialog --> Join: Join anyway
    Acquire --> Decide: lease rejected (someone was faster)
    Acquire --> Starting: lock is mine (heartbeats start NOW)
    Starting --> Hosting: RCON answers
    Starting --> Publish: server failed to start (release, world unchanged)
    Hosting --> Restarting: Restart server
    Restarting --> Hosting: Cancel / started (with the changes, or as before)
    Restarting --> Stopping: can't run again (session saved as of the restart)
    Hosting --> Stopping: auto-stop / Stop & save / window close / console "stop"
    Hosting --> LockLost: heartbeat lease rejected
    Stopping --> Publish
    Publish --> SafeToLeave: push applied + ls-remote verified, then history trim (§4.6)
    Publish --> UploadPending: network down → "don't leave yet" (retrying)
    UploadPending --> SafeToLeave
    LockLost --> [*]: server stopped, session kept as backup branch
    Join --> [*]
    SafeToLeave --> [*]
```

### 5.2 Step by step

0. **Start screen (D-024).** The window opens and waits, with **Play**, **Server mods** (§3.1) and **Server settings** (§3.2), a line saying how many changes are waiting in each, and a note if the last session isn't finished. Each press of Play runs a fresh controller; afterwards the window offers **Play again** and **Close**.
1. **Guard and preflight.** A single-instance file lock (`state/tool.lock`) comes first. Then these checks, each with a plain-language fix:
   - **Java ≥ 25.** The tool reuses *its own JVM* for the server and never uses `java` from PATH.
   - **git present.** On a Mac, `xcode-select -p` is checked before touching `/usr/bin/git`.
   - **Data dir allowed** (not OneDrive or iCloud), and enough free disk.
   - **git works** (`git --version`), and the world repo URL is configured.
   - **Same world (D-022):** an existing clone whose `origin` isn't `world_repo_url` stops Play with "This computer has a copy of a different world" and how to switch (rename the folder). Nothing is touched first. The URLs are compared ignoring case, slashes and a trailing `.git`.
   - GitHub access is proven by the first fetch (recovery / read); a failure is shown in plain language (no network, SSH key refused, repo not found).
   - **Port 25565 free** is checked only when about to host (a joiner doesn't need it). Port checks bind to loopback only, so they never trigger a Windows Firewall prompt.
   - **Prism configured** (a warning only).
   - **Git maintenance** (`reflog expire` + `gc --prune=now`, "Tidying up…") runs **here**, never after "Safe to leave", and only when no journal exists (a running session's commits aren't referenced by local refs). It runs when any of these is true: more than 2,000 loose objects; loose objects of 100 MB or more; or 100 MB or more that nothing references any more (`count-objects` size minus `rev-list --all --objects --disk-usage`: sessions a history trim dropped, old amended session commits). On a git without `--disk-usage` (older than 2.31) only the loose-object rules apply. `backup/*` branches are kept, and keep what they point at.
2. **Recovery** (§6) runs if the journal exists, can't be read, or the remote lock says *HOSTING by me*.
3. **Read:** `git fetch origin +main:refs/remotes/origin/main`, then **check the tip is intact** (it has `lock.properties` and `pack.properties`; otherwise stop with "The shared world on GitHub looks damaged", D-021), then parse `lock.properties` and check `protocol` and `tool_min_version`. This is cheap during someone else's session, because only the lock blob changes.
4. **Decide** (pure function, fully tested):

   | Remote lock | Action |
   |---|---|
   | FREE | **Host** |
   | HOSTING/SAVING by **me** | → Recovery (never join myself) |
   | HOSTING by other, online, TCP probe of `join_address` OK | **Join**: sync the Server mods folder, run Prism `--launch <id> --server <addr>` |
   | HOSTING by other, online, probe fails | "Friend's server is starting or unreachable" [Retry] [Cancel] |
   | SAVING by other, under 15 min | "Friend is saving…" (re-checks automatically) |
   | HOSTING by other, not responding or offline (or SAVING over 15 min) | **Takeover dialog** [Take over] [Join anyway] [Cancel] |
   | `protocol` / `tool_min_version` newer than this tool | "Update the tool" (the launcher's `git pull` usually handles it) |

5. **Host.**
   - **Check there's no unpublished local work**; any found gets backed up first.
   - Reset to `origin/main`, then `git clean -fd`. The clean matters: it removes stale region files from an old fork, while leaving ignored files such as libraries alone.
   - **Server mod changes** (§3.1), then **server settings changes** (§3.2): sync each folder, check, ask. Nothing is written to the world copy yet.
   - **Acquire**, and start heartbeats **immediately**. The first run can spend minutes downloading.
   - **Prepare:**
     - copy the confirmed server mod changes into `pack/mods` (§3.1 step 4) and the confirmed settings changes into `server/` (§3.2);
     - mirror `pack/mods` to `server/mods`;
     - if Prism is configured, check the instance's MC and loader versions (mods in the player's game are left alone);
     - generate `server.properties` and `eula.txt` (the EULA is accepted once per machine, explicitly).
6. **Run.**
   - **Server process:** `<java> -Xmx<cfg> -Dstdout.encoding=UTF-8 -jar fabric-server-launch.jar nogui`.
     - **stdout goes to a log file**, never a pipe that can fill up and block the server, and the tool tails it for hints: `Done (`, `FAILED TO BIND`, crashes.
     - **Readiness = RCON accepts a login.**
     - stdin is kept only as a fallback control channel.
   - **Client:** `prismlauncher --launch <instance> --server 127.0.0.1:25565`.
   - **Keep the machine awake:** Windows uses `SetThreadExecutionState(ES_CONTINUOUS|ES_SYSTEM_REQUIRED)` via FFM, from one long-lived thread. Mac uses `caffeinate -i -w <server pid>`.
   - **Players** come from RCON `list` every 30 s.
   - **Whitelist and operators:** once ready, every listed player is whitelisted and made an operator (§3).
   - **Server console (D-025):** the Play window shows the server's output (the tail of the console log) in a **Server console** panel, with a command box. A command (leading `/` optional) goes to the server over RCON, only while hosting, and the reply is shown with colour codes removed. The tool logs each command. `stop` (any case) is not sent: it means **Stop & save now**, so a console stop always saves and uploads. The console only exists on the host's window; on another computer, players use `/commands` in the game as operators.
   - **[Restart server] (D-027):** confirmed in the window, then, with the world still reserved and heartbeats running:
     1. Check the changes waiting in both folders (`pendingAgainst`, nothing synced) and ask, with *Apply and restart / Restart without them / Cancel*. The server is still running, so Cancel changes nothing.
     2. Stop the server (the world is saved to disk). If it didn't stop cleanly, don't start it again: go to Stop and Publish.
     3. Remember every file the changes touch (`state/tmp/restart-undo`), then apply them to the world copy.
     4. Start again with the same RCON port and password (the journal gets the new PID). Ready → whitelist and operators, back to Hosting, and the window says what changed.
     5. Not ready → undo the changes and start as before; they stay waiting in the folders, and the window says so. If even that fails, the session is saved and uploaded as it was at the restart.
     - Auto-stop starts over with the first-join grace, so everyone has time to reconnect.
   - **Auto-stop** runs 5 min after the last player leaves, with a 20 min grace period before the first join. The UI shows a countdown and **[Keep running]**, which restarts whichever countdown is running.
   - **[Stop & save now]** is the "I'm leaving" button.
7. **Stop.**
   - Send RCON `stop` (stdin as fallback).
   - Wait for the log to show that saving has finished, then allow **30 s and kill it if it's still alive**. Fabric servers sometimes hang after saving, but by then the world is on disk.
     - **Marker (verified on 26.3):** 26.3 no longer prints *All dimensions/chunks are saved*. It logs `Saving chunks for level …` per dimension, closes the levels, and only at the very end of its stop routine logs `Thread RCON Listener stopped`. Because RCON is always on, that line is the "world is on disk" signal. Older versions' line is still accepted.
     - RCON listens on all interfaces (vanilla has no separate RCON bind address). It's protected by the random 32-character per-session password, the firewall rule opens only 25565, and the friend's Tailscale grant only allows `tcp:25565`.
   - A crash (exit code or new crash report) → *"The server crashed. Save the world anyway?"* (default yes; the previous save point always stays in history).
8. **Publish.**
   - Push a **SAVING** heartbeat, so the other side shows "saving", not "stale".
   - `git add -A`, then **refuse any file over 95 MB** with a message naming it and saying how to exclude it.
   - Commit F, push, verify with `ls-remote`, then clear the journal.
   - **History trim** (§4.6, "Finishing up…"): keep the newest 5 save points on GitHub. It never fails the run; it takes a few seconds: the repack (1–7 s) and a push of a few hundred bytes (timeout 60 s).
   - **World size** (D-033): `rev-list --objects --disk-usage refs/remotes/origin/main` (what a fresh download weighs; a little high while loose objects are around) and the number of save points go to `state/world-size.properties` (`\n`, UTC, atomic). The same is measured after the first fetch of every Play. At or above `world_size_warn_mb` (1024) it's logged as a warning. The start screen shows it only where `local.properties` has `show_storage=true` (the user's computers), turning orange at the limit; it only reads the file, so it never runs git beside a session.
   - → **"✅ Saved to GitHub: safe to leave."** Then sync the Server mods folder; changes still waiting (made during the session, or not applied) are mentioned.
   - **If the upload fails:** *"⚠ Not uploaded yet: don't leave"*, with retries and backoff, plus **[Leave anyway]**, which explains that the session uploads on the next Play.
9. **Closing the window while hosting** → confirm, then run the stop and publish flow. There's also a best-effort shutdown hook.

### 5.3 Host session (sequence)

```mermaid
sequenceDiagram
    participant U as You
    participant P as Play tool
    participant G as GitHub (mc-world)
    participant S as Fabric server
    participant M as Minecraft (Prism)
    U->>P: double-click Play, then press Play
    P->>G: fetch main → lock FREE (tip T)
    P->>U: server mod changes? (only if the Server mods folder changed)
    P->>G: push S=HOSTING(me) lease T
    G-->>P: ok (you hold the lock)
    loop every 60 s
        P->>G: push heartbeat lease=last
    end
    P->>S: start (stdout → log file)
    P->>S: RCON login ✓ (ready)
    P->>M: --launch inst --server 127.0.0.1
    Note over U,M: play… (the friend can join via Tailscale)
    P->>S: RCON list → 0 players for 5 min
    P->>S: RCON stop → "Thread RCON Listener stopped"
    P->>G: push SAVING lease=last
    P->>G: push F = world + FREE lease=last
    P->>G: ls-remote == F ✓
    P->>G: push F′ (newest 5 save points rebuilt) lease=F
    P->>U: ✅ Safe to leave
```

## 6. Recovery

**Damaged tip first (D-021):** right after fetching, before any recovery case is chosen, a remote tip missing `lock.properties` or `pack.properties` stops Play. Nothing local is touched: no backup, no reset, and the journal is kept. Independently, `resetHardClean` refuses such a commit on every path (lock lost mid-session, join), as the last line of defence.

The **journal** (`state/session.journal`) is written at every phase change by **FileChannel.force → ATOMIC_MOVE → best-effort directory fsync**.

```
phase=ACQUIRING|HOSTING|STOPPING|PUBLISHING   session_id  base=<T>
last_pushed=<sha>   inflight=<sha,...>   final=<F sha>   rcon_port  rcon_password  server_pid  started_at
```

An **unreadable journal (garbled, empty or zero-filled) means "recovery required"**. It's never treated as "no session".

| Situation (after resolving `inflight` via `ls-remote`) | What the tool does |
|---|---|
| `.git/index.lock` left behind, no git running | delete it |
| Corrupt index | delete the index, then `git reset` |
| Corrupt objects | **not automated in the PoC**: the git error is shown. Planned: re-fetch, then re-clone as a last resort (keeping the working tree as a backup folder first) |
| Phase ACQUIRING, remote = base (the acquire never landed) | forget the journal, decide normally |
| Phase ACQUIRING, remote moved on, working tree clean (server never ran) | forget the journal, decide normally |
| **Remote is still mine**, phase ACQUIRING, server never started, tree clean | resume silently: heartbeat, then host |
| **Remote is still mine**, server still alive (PID and RCON work) | **reattach**: show the hosting screen again |
| **Remote is still mine**, server dead (power cut or crash) | *"Your last session ended unexpectedly at ~HH:MM. Nobody else played since. [Continue playing] [Discard → last saved version]"*. **Continue** runs the server on the local world, so Minecraft repairs it, and publishes only after a clean load and stop, so a torn world is never uploaded unchecked. **Discard** resets to T and publishes a fresh FREE commit. |
| **Remote is still mine**, phase PUBLISHING, `final` not landed | re-push the **identical** F |
| Remote = `final` | finish (update local refs, clear the journal) |
| **Remote moved on** (someone took over) | commit the working tree to local branch `backup/<session>` (temporary index), `reset --hard` + `clean -fd` to the remote, and explain |
| No journal (or an unreadable one), but the remote says HOSTING(me) | rebuild the state from the remote (base = first parent) and treat it as "remote is still mine, server dead" |
| Unreadable journal, remote not mine | keep any local changes as a `backup/…` branch, reset to the remote, carry on |
| No journal, but the working tree has changes | same: backup branch, reset, explain |

Every "Continue" or re-attach then **resumes** as described in §4.5: an immediate heartbeat first.

**History trims need no recovery** (§4.6): the trim runs after the journal is cleared, and whether it landed or not, GitHub holds the same world. A computer whose local `main` is on the pre-trim history just resets to the tip on its next Play.

## 7. Failure matrix

| # | Scenario | Outcome |
|---|---|---|
| 1 | Both press Play at the same moment | One lease wins; the other re-reads and is offered **Join** |
| 2 | Key card pulled mid-session | Desktop dead; the lock goes stale after 15 min. The friend can take over from the last save point, losing the session on the desktop, which becomes `backup/<session>` when the desktop next runs Play. Otherwise the user comes back, gets **Continue**, and loses nothing |
| 3 | Key card pulled mid-upload | The push either landed or it didn't (CAS). Recovery resolves via `inflight` and re-pushes the identical F |
| 4 | Network drops mid-session | Warning banner; heartbeats retry. Over 10 min → self-fencing warning |
| 5 | MacBook lid closed while hosting | Same as #4, plus sleep detection on wake. If the friend took over meanwhile → lock lost → backup branch |
| 6 | Original host returns after a takeover | Its next lease fails → lock lost: server stopped, session kept as `backup/<session>` |
| 7 | Server crashes | "Save anyway?" (default yes); crash report path shown |
| 8 | Server hangs after saving | Killed 30 s after the saved line |
| 9 | Tool crashes while the server runs | Next Play reattaches via the journal (PID + RCON password) |
| 10 | Local repo corrupted by a power cut | fsync settings make this unlikely; index/object repair, then re-clone |
| 11 | Tool versions differ between the two machines | `protocol` / `tool_min_version` gate; launcher auto-updates |
| 12 | A mod writes a huge cache file in the world | Publish refuses files over 95 MB, naming the file |
| 13 | First run on a machine (downloads) | Heartbeats already running; UI explains the wait |
| 14 | A player's game lacks a mod the server needs | Minecraft refuses the join and names the mods. Players install client mods themselves (D-023); the confirm dialog reminds them |
| 15 | A new server mod breaks the server | The server doesn't start; the world is released unchanged, the message names the session's mod changes, and they stay pending in the Server mods folder |
| 16 | Data folder inside OneDrive/iCloud | Refused at preflight |
| 17 | The server's `list` reply has an unexpected format (e.g. changed in a new version) | Auto-stop is switched off for that session (never stop on a guess while people may be playing); a banner asks the host to press Stop & save |
| 18 | Key card pulled while the **laptop** hosts | The laptop runs on battery, but the router is dead: it behaves like #4. Upload or heartbeats wait for the network. If nobody takes over, the session uploads when power returns; if the friend takes over after 15 min, it becomes `backup/<session>` (#6). The laptop must not sleep (lid open, or lid action "do nothing") |
| 19 | The world on GitHub is damaged (e.g. a bad hand-made commit removed `lock.properties`) | Play, recovery and `add-player` refuse it: "looks damaged", nothing local changed, nothing pushed; `status` prints DAMAGED. Repair by hand from history (D-021) |
| 20 | `world_repo_url` changed (test world → real world) but the old clone is still there | Play, `add-player` and `status` refuse or warn ("a copy of a different world"); nothing is touched. Fix: rename `world` (D-022) |
| 21 | A file in the Server mods folder can't run on the server (Forge, client-only, half-downloaded, two versions) | Listed with what to do; nothing applied. **Play without them** or **Cancel** (§3.1) |
| 22 | The Server mods folder is deleted, or its snapshot is lost | Refilled from the shared list; never read as "remove every mod" |
| 23 | Both players change the mod list between sessions | Untouched files follow the shared list; each player's own changes stay pending until they host. Two versions of one mod are refused as duplicates |
| 24 | The folder changes while the confirm dialog is open | Only the checked content is applied; otherwise the world is released unchanged and Play says "press Play again" |
| 25 | Key card pulled (or the network drops) during the history trim | The world is already published. A repack cut short leaves the old packs in place (git writes and fsyncs the new pack before deleting anything). The trim's push landed or it didn't (CAS); either history holds the same world, nothing to recover. An untrimmed history is trimmed at the next session end (§4.6) |
| 26 | Someone presses Play between a publish and its trim | Whoever pushes first wins. If the acquire wins, the trim is MOVED_ON and the new host's session trims at its end; if the trim wins, the acquire's lease fails and Play re-reads and decides again (#1) |
| 27 | GitHub keeps dropped history for a while | Not visible from here: the size shown is what a fresh download weighs. GitHub frees unreachable data on its own schedule. A new repo is the last resort (D-030) |
| 28 | `restore` while someone plays, or someone presses Play during a restore | Refused while the lock isn't FREE ("Bob is playing"). A race is lost safely: the restore's lease fails, it re-reads and refuses; the host's lock stands (§3.3) |
| 29 | A computer still on the pre-trim history (e.g. it was off for a while) | Its next Play fetches with `+main` and resets to the tip; no backup branch, because only working-tree changes are backed up (§4.6) |

## 8. Cross-platform notes
- **Launchers**
  - **Windows:** `Play.cmd` pulls the tool repo, finds JDK 25 explicitly (`HANDOFF_JAVA_HOME`, `state/java_home.txt`, or the newest `Program Files\Eclipse Adoptium\jdk-2*`), copies the jar to `%LOCALAPPDATA%\mc-handoff\` and starts `javaw` on the copy. Windows locks running jars, so running a copy means the next `git pull` can always replace `dist\mc-handoff.jar`. The file must keep CRLF endings (cmd.exe mis-finds labels in LF-only batch files).
  - **macOS:** `Play.app` uses `java_home -v 25+`, absolute paths (Finder gives apps a minimal PATH), and `exec java`. `Info.plist` sets `LSAppNapIsDisabled`. The script must keep LF line endings and the exec bit.
- **Gatekeeper** never sees the app, because it arrives via `git clone`, which leaves no quarantine flag.
- **Text files the tool writes** use `\n` and UTC timestamps. The server's `Done` regex accepts both `1.234s` and `1,234s`.
- **Native access:** the jar manifest declares `Enable-Native-Access: ALL-UNNAMED`, which the Windows sleep blocker (FFM) needs.

## 9. Deferred (not in the PoC)
- ~~History pruning~~: **built** in tool 0.4.0 as the history trim (§4.6, D-030), with snapshots and restore (§3.3).
- **Chunk trimming** (deleting chunks nobody built in, to shrink the world itself): only once the world is old enough (the user, 2026-12-13). It breaks the "world is a black box" rule, so it needs its own decision.
- **Live checkpoints** (in case of a power cut mid-session): `save-off` → copy changed files to a staging dir → mtime check → `git --work-tree=staging add`.
- **Setup wizard:**
  - SSH key generation;
  - an elevated Windows firewall rule (`profile=any`, remote 100.64.0.0/10, and removing `java.exe` block rules);
  - Tailscale grants;
  - Prism detection.
- **Maintenance mode** (Minecraft / Fabric Loader version upgrades under the lock; mods are covered by §3.1), **offline play** (optimistic), and **"save & shut down PC"**.

## 10. Testing
Run with `tool\build.ps1 test` (Windows) or `tool/build.sh test`; an optional filter runs matching tests only (`tool\build.ps1 test Controller`). 76 tests, about 10 minutes on the dev laptop (mostly git process start-up on Windows).

- **UnitTests** (pure): journal round trip / missing / zero-filled / truncated; the whole Decide table, including clock skew, tool-too-old and "never probe an empty address"; every `Recovery.analyze` case; server log and `list` parsing; properties, lock and version parsing; save points (runs of the same world; heartbeats, add-player and released sessions don't count; 0 switches trimming off); a rebuilt commit changes only its parent (signature dropped, message untouched even where it looks like a header); the world-size line (under, at and over the limit) and its file (`\n`, UTC, garbage reads as "not measured").
- **ModsTests** (§3.1, pure files): Fabric version predicates (ranges, `~`, `^`, wildcards, lists, pre-releases, "can't tell"); jar recognition (Fabric with `provides` and bundled jar-in-jar ids, client-only, Forge, NeoForge, Quilt, plain jar, not a zip, broken `fabric.mod.json`); the three-way folder sync (the player's additions, removals and replacements survive a sync while untouched files follow the friend's changes; a deleted folder or lost snapshot never reads as removals); apply copies exactly the checked content and refuses a file changed since; import takes only jars and leaves the original; the plan (update by mod id removes the old file, a lost dependency names the removed provider, wrong Minecraft version, client-only and Forge refused, duplicates and oversized files refused, bundled modules and the loader's own `mixinextras` satisfy dependencies).
- **SettingsTests** (§3.2, pure files): `server.properties` ↔ `server.base.properties` and nested `config/` files sync three-way (the server's rewrite of an untouched config follows, a folder the sync empties is tidied, junk files are ignored, a deleted `server.properties` comes back without being a change); `pendingAgainst` drops changes the world already has without moving the snapshot; the plan lists `old → new`, refuses managed keys (`online-mode`, `level-name`, RCON) and unreadable values, warns about world generation, flags oversized files, and treats a comment-only edit as no change; the generated `server.properties` pins `level-name=world` and the other managed settings while keeping the shared ones.
- **RepoTests:** byte-exact round trip of binary, CRLF and Unicode-named files between two clones (this laptop has a global `core.autocrlf=true`, so this really tests the repo settings); the `server/` allowlist (logs, mods, libraries, `server.properties` ignored; whitelist and mod configs tracked); corrupt-index repair; stale `*.lock` removal; the oversized-file check; `resetHardClean` refuses a commit without `lock.properties` and leaves the working tree alone; repo URL matching (`.git`, case, slashes; test ≠ real).
- **LockProtocolTests:** a real concurrent acquire race (exactly one wins); heartbeat and publish after a takeover are both rejected and leave GitHub untouched; no commit is ever reused and every session commit's parent is the base; pending pushes resolve as landed / not landed / unknown; an offline publish followed by a "restart" re-pushes the **identical** final sha; discard releases the base world with a fresh commit.
- **ServerTests** (FakeServer as a separate JVM): readiness via RCON, players via `list`, clean stop; kill after the saved line when the server hangs; crash on start detected with its crash report; readiness can be cancelled.
- **HistoryTests** (§4.6, §5.2 step 1):
  - eight sessions, with an add-player and a released session among them: from the sixth world state on, GitHub keeps exactly five save points, rooted at a parentless commit; every kept commit has the original's tree and (parent aside) raw object; **GitHub receives no tree or blob, only commits** (fails without the bitmap: 46 world objects re-sent); `main` never repeats a sha; the dropped states are unreachable, and a gc on the bare repo frees them;
  - Bob presses Play between Alice's publish and her trim: the trim stands back (MOVED_ON), Bob's lock and heartbeats are fine, and Bob's own publish then trims;
  - GitHub unreachable during the trim: UNKNOWN, nothing changed anywhere; the next try trims;
  - the real controller: a copy on the old history plays without a backup branch, its session end trims GitHub to five save points ("Finishing up…"), its local `main` follows, and the size file is written;
  - a takeover after which the trim rebuilt the absent host's base: the absent host's next Play still keeps its session as a backup;
  - each trim's repack clears what the previous trim left; "Tidying up…" runs for what the last trim left, the dropped data leaves the computer, and `fsck` passes.
- **AdminTests** (`add-player`, `snapshot`, `restore`):
  - `snapshot`: the bundle holds one parentless commit with the latest *saved* world (not the session being played), the same raw commit apart from the parent, no leftover ref or temp file; a second run is a no-op; no clone or a different world are refused;
  - `restore`: lists save points and snapshot files; a dry run pushes nothing; `--yes` from a snapshot brings the old world back (later files gone) with today's lock and player list, on top of the replaced version, differing from the snapshot only in `lock.properties`/`pack.properties`; running it again is a no-op; a save point from the history works too; the next host plays the restored world and whitelists today's players;
  - `restore` refuses while someone plays (and on the host's own computer) and loses a race to someone pressing Play without touching their lock; unknown targets and a bundle that isn't a world are refused;
  - `add-player`:
    - only `pack.properties` changes (diff against the old tip), with a fresh commit and the lock untouched, and the next host whitelists the name;
    - an already-listed name (any case) is a no-op;
    - it refuses while someone else hosts, and on the host's own machine, and works once the world is free;
    - it loses a race to someone pressing Play between its read and its push, then re-reads and refuses, so the host's lock stands;
    - invalid names and a missing clone are refused;
    - `withPlayers` keeps every other line byte for byte.
- **ControllerTests** (the real `PlayController`, a scripted UI): Alice plays → auto-stop → safe to leave → Bob's first Play clones and continues the world → Alice's old copy catches up; Bob joins while Alice hosts (and the lock is untouched); power cut → Continue publishes the pre-cut progress; power cut → Discard restores the last save; Bob takes over an offline Alice, then Alice's next Play keeps her session as a backup branch and continues from Bob's world; a host whose lock is taken mid-session stops, keeps a backup and says so; a server that can't start releases the world unchanged; an unreadable `list` reply disables auto-stop instead of stopping on a guess; a damaged world on GitHub is refused by Play (an existing copy and a first-time clone), by recovery mid-session (journal kept, no backup or reset) and by `add-player`, and nothing is pushed; a clone of a different world is refused by Play and `add-player` until the folder is renamed, and then Play clones and hosts the new world while the old one is never written.
  - **Server mods:** Alice drops three mods → confirm → they're in `pack/mods` on GitHub and the server ran with them; Bob's first Play fills his folder without asking; Bob drops a new version and deletes a mod → the dialog lists the update, the removal and its warning → GitHub has the new list and Bob's folder dropped the old version by itself; Alice's next Play follows without asking and her server runs exactly that list. A mod that stops the server is never saved: world released unchanged, the message names it, and it stays pending. Forge and client-only files are explained; Cancel pushes nothing (not even a lock), "Play without them" hosts and keeps all changes pending. A joiner with a waiting mod is told it waits for their next hosted session, and it never reaches the world.
  - **Server settings:** Alice's folder shows the shared settings after her first Play, and the server started with the managed values; she changes `view-distance` and adds a mod config → the dialog lists both → GitHub has them and the server ran with them; Bob's Play follows without asking; Bob's `online-mode=false` is refused with the reason and Cancel pushes nothing.
  - **Console and operators:** commands with and without `/` return the server's answer (colour codes removed, "(done)" for none); `stop` ends the session with a normal save and upload; there's no console before or after hosting; every listed player is in `ops.json` on GitHub, and a console whitelist change is saved with the world.
  - **Restart:** a settings change made while hosting is asked about and in use after **Restart server**, and no longer counts as waiting; then a mod that crashes the server plus another settings change → the failed start is undone and the server runs again as before; one session, three starts, and only the working change reaches GitHub while the bad mod and the undone setting still wait in the folders.
- **FakeServer** (test classpath) behaves like a Fabric server on the outside: it prints `Done`, speaks minimal RCON (`list`, `stop`, `whitelist add`, `op` (with a colour code in its reply), `time set day`, `say`, scripted joins and leaves), writes world files with CR/LF/NUL bytes and a `session.lock`, and has `crash`, `hang` and `slow` modes. A mod named `*crashes-server*` in `mods/`, or a `motd` containing that, crashes it at start; each successful start appends the settings it read to `world/data/starts.txt`, and on stop it records its mods in `world/data/mods.txt`. It binds to loopback only.
- **Real checks (M5):**
  - the Fabric 26.3 server's log lines and RCON behaviour;
  - GitHub's lease behaviour;
  - the size of one session's push.

## 11. Tailscale access (setup)
- The friend is invited to the user's tailnet (the free Personal plan allows 6 users).
- **No tags** (D-028). The grants policy:
  - lets the user reach everything, including the friend's Mac when it hosts;
  - lets the friend reach only `tcp:25565` on the user's devices (only a hosting server listens there);
  - lets each user reach their own devices.
- The default allow-all rule is removed. The policy's `tests` accept the friend on 25565 and deny them 22, 445 and 25575 (RCON).
- The exact policy text is in [SETUP-mac.md](SETUP-mac.md), step A3. It hasn't been saved to the real tailnet yet.
