# Status

_Last updated: 2026-12-12 (session 1)._

## Where we are
The **PoC is complete and fully tested against fakes**: a local bare repo stands in for GitHub and a FakeServer for Minecraft. It has **not yet run against real GitHub or a real Fabric 26.3 server**; that's M5.

`tool\build.ps1 test` → **36 passed, 0 failed** (about 4 min). That covers the whole Play flow: host, auto-stop, publish, hand-over, join, takeover, lock lost mid-session, power-cut Continue and Discard, a server that won't start, and an unreadable player list (never auto-stops on a guess). See DESIGN.md §10.

## Milestones
- [x] **M0:** scaffolding: `git init`, CLAUDE.md, README, STATUS, DECISIONS, `.gitattributes` and `.gitignore`.
- [x] **M1:** DESIGN.md (lock protocol, state machine, recovery, failure matrix) and DECISIONS D-001…D-016.
- [x] **M2:** core library and tests: git ops, LockProtocol, Journal, Recovery, Decider.
- [x] **M3:** server process (RCON, log tail, readiness, players, auto-stop, kill after the saved line, crash detection), sleep blocker, mod mirroring, TCP probe, Prism launch.
- [x] **M4:** Swing Play window, `init-world`, `status`, Windows and macOS launchers, build scripts.
- [ ] **M5:** real run (needs the user; see Next steps).

## Next steps (in order)
1. ~~**The user creates empty private GitHub repos**~~ ✅ done 2026-12-12:
   - tool: `git@github.com:Pawapetie/mc-handoff.git`
   - test world: `git@github.com:Pawapetie/mc-world-test.git` (used via a `world_repo_url` override in this laptop's `local.properties`, so `config/shared.properties` stays empty until the real `mc-world` exists)
2. ~~**SSH key on this laptop**~~ ✅ done 2026-12-12: `~/.ssh/id_ed25519` (ed25519, no passphrase, comment "mc-handoff laptop", fingerprint `SHA256:jdf4fAL0r188opDBopdn9nkNzWef9wsiRpozX5HH9dI`), added to the Pawapetie GitHub account. GitHub's host key is pinned in `~/.ssh/known_hosts` (checked against the published fingerprint). Both repos were confirmed reachable and empty.
   - This key is **for the laptop only** (development and M5 tests). The desktop gets its **own** key, generated on the desktop; the friend gets one on their Mac, added to *their* GitHub account. Private keys are never copied between machines. Each one can be revoked separately on github.com.
3. **First commit** ✅ `cba1328` (local, on `main`). **Next:** push to `mc-handoff` (Claude asks first).
4. **M5 on this laptop:**
   - set `world_repo_url` to `mc-world-test`;
   - run `init-world` (real Fabric download);
   - press Play with a real Fabric 26.3 server: confirm the log lines, RCON, the stop and the first-run download time;
   - check the Play window visually;
   - measure one session's push size;
   - simulate a power cut (kill the tool and server mid-session) and check the recovery dialog.
5. **Prism on this laptop** (Claude asks before installing) to test the automatic client launch and the `mmc-pack.json` version check.
6. **Friend's Mac:** test `Play.app`: Java 25 via `java_home`, git via Xcode CLT, the Tailscale `utun` IP, the "allow incoming connections" prompt, App Nap, and `caffeinate`.

## Needs verification (assumptions in the code)
- **Log lines.** Fabric 26.3's exact lines: `Done (…s)!` and `All dimensions are saved` (the regex also accepts `All chunks are saved`). See `ServerLog.java`.
- **RCON.**
  - It must accept logins as soon as the server is ready. Readiness = RCON login.
  - `list` must keep the format `There are N of a max of M players online: a, b`.
- **Real GitHub over SSH.** That `--force-with-lease` with an explicit sha behaves the same way as the local bare repo does (expected), plus timing and pack sizes.
- **Prism.**
  - That `--launch <instance> --server host:port` works on 26.3.
  - The macOS data directory (`~/Library/Application Support/PrismLauncher`).
  - The `mmc-pack.json` component UIDs (`net.minecraft`, `net.fabricmc.fabric-loader`).
- **Windows sleep blocker (FFM).** It runs in the tests without errors, but nothing has yet checked that it actually holds the machine awake. Check with `powercfg /requests` while hosting.
- **`init-world` download path** (meta.fabricmc.net). The tests use `--no-download`.
- **The Swing window** has not been looked at on screen yet; the tests use a scripted UI.

## Open questions for the user
- Minecraft usernames for both players (for `init-world --players`).
- How much RAM the desktop can give the server (`server_xmx`, default 4G).
- The Prism instance name, and the mod list for `pack/mods`.
- Is the friend comfortable installing Git, Java 25, Tailscale and Prism, and cloning a repo? A short step-by-step guide for them may be worth writing.

## Known limitations (by design, for now)
- Corrupt git objects aren't repaired automatically; the error is shown.
- No history pruning: repo size is logged and warned above 3 GB.
- No mid-session checkpoints: a power cut loses nothing (Continue), but a takeover means the absent host's session survives only as their local backup branch.
- The deferred items in DESIGN.md §9: setup wizard, maintenance mode, offline play, save & shut down.
