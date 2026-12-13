# Play: a shared Minecraft world without a server

Two friends, one modded **Minecraft Java 26.3 / Fabric** world, and no always-on server. The world lives in a private GitHub repo. Whoever wants to play opens **Play** and presses the **Play** button:

- **Nobody is playing:** Play downloads the latest world, reserves it, starts the server and opens Minecraft. When everyone has left, it stops the server, uploads the world and says **"✅ Saved to GitHub — safe to leave"**.
- **Your friend is playing:** Play opens Minecraft and connects you to their server.
- **Your friend is saving:** Play waits and carries on by itself.
- **Your friend's computer went off mid-session:** Play explains, and lets you take over from the last saved world. Their unsaved session is kept as a backup on their computer.
- **Your own computer lost power mid-session:** next time, Play offers *Continue playing* (nothing is lost) or *Discard*.
- **You want different server mods:** click **Server mods** (or drop `.jar` files onto the Play window) and change the folder like any mods folder. The next time you host, Play lists your changes and asks before adding them (see below).
- **You want different server settings:** click **Server settings** and edit `server.properties` or a mod's config file in any text editor. They're used the next time you host, or right away with **Restart server** (see below).
- **You want to run a command:** while you host, type it in the Play window's **Server console** (e.g. `time set day`), or in the game: everyone on the player list is an operator.

The reservation is a compare-and-swap push to GitHub, so two people can never host at once, even when both press Play at the same moment. The full design is in [docs/DESIGN.md](docs/DESIGN.md).

## What each computer needs (one-time)

Step-by-step guides: [docs/SETUP-desktop.md](docs/SETUP-desktop.md) (Windows) and [docs/SETUP-mac.md](docs/SETUP-mac.md) (the friend's Mac, including the owner's GitHub and Tailscale steps).

| | Windows | macOS (Apple Silicon) |
|---|---|---|
| Git | [Git for Windows](https://git-scm.com) | `xcode-select --install` in Terminal |
| Java 25 | [Eclipse Temurin 25 JDK](https://adoptium.net) (.msi) | Eclipse Temurin 25 JDK, aarch64 (.pkg) |
| Minecraft | [Prism Launcher](https://prismlauncher.org) with an instance for 26.3 + Fabric | same |
| Network | [Tailscale](https://tailscale.com), signed in | same |
| GitHub | an SSH key added to your GitHub account | same |

Then:

1. **Clone the tool** somewhere outside OneDrive or iCloud (and on a Mac, not in Documents or Desktop):
   `git clone git@github.com:<owner>/mc-handoff.git`
2. **Fill in `~/MinecraftHandoff/state/local.properties`.** The first Play run creates the file.
   ```properties
   machine_name=Alice's desktop
   # RAM for the server when this computer hosts
   server_xmx=6G
   # Forward slashes are fine on Windows too. Comments must be on their own line.
   prism_exe=C:/Users/me/AppData/Local/Programs/PrismLauncher/prismlauncher.exe
   # The instance's folder name in Prism
   prism_instance=SharedWorld
   # Only on the computers of whoever looks after the world: show its size on GitHub on the start screen
   show_storage=true
   ```
3. **Start Play.** Windows: `launchers\windows\Play.cmd` (make a desktop shortcut to it). macOS: `launchers/macos/Play.app` (drag it to the Dock).

### Hosting from Windows: allow the friend in through the firewall
Run this once in an **administrator** PowerShell. It only allows Tailscale addresses:
```powershell
New-NetFirewallRule -DisplayName "Minecraft (Tailscale only)" -Direction Inbound -Protocol TCP -LocalPort 25565 -RemoteAddress 100.64.0.0/10 -Action Allow -Profile Any
```
On a Mac, click **Allow** when macOS asks whether Java may accept incoming connections.

### Creating the shared world (once, by the owner)
1. On github.com, create an **empty private** repo for the world, with no README and **no branch protection or rulesets**. Invite your friend.
2. Put its SSH URL in `config/shared.properties` (`world_repo_url=`) and commit that change in the tool repo.
3. Run:
   ```
   java -jar dist/mc-handoff.jar init-world --players YourName,FriendName
   ```
   Use the Java 25 `java`, not an older one on PATH. This picks the latest stable Fabric loader for 26.3, adds the Fabric server launcher, and uploads the empty world skeleton. Add server mods afterwards with the Server mods folder (below).

### Server mods
The **Server mods** button in the Play window opens `~/MinecraftHandoff/server-mods`, which holds the server's full mod list:
- **add** a mod: put its Fabric `.jar` there (or drop it onto the Play window);
- **update** one: put the new `.jar` there; the old version is replaced automatically;
- **remove** one: delete its `.jar`.

Nothing changes until you press Play and **host**. Play then lists your changes, warns about anything odd (wrong Minecraft version, a missing required mod, removing a mod deletes its blocks from the world) and asks: *Apply and play*, *Play without them* or *Cancel*. Files that can't run on a server (Forge, client-only mods, half-downloaded files) are refused with an explanation. The changes are kept only if the server starts with them; then every host uses them, and everyone's folder follows. If your friend is hosting, your changes wait for your own next session.

These are **server** mods only. Your own game's mods (minimaps, shaders…) stay in your launcher; mods that add blocks, items or creatures must be in both places.

### Server settings
The **Server settings** button opens `~/MinecraftHandoff/server-settings`:
- `server.properties`: Minecraft's own settings (`view-distance`, `difficulty`, `pvp`, `motd`, `max-players`, `spawn-protection`, …), one `name=value` per line;
- `config/`: the server mods' own settings files. A mod creates its file the first time the server runs with it, and it then appears here.

Edit them with any text editor. As with mods, nothing changes until you host: Play lists the changes (`view-distance: 10 → 12`) and asks first. Values Minecraft can't read (`pvp=maybe`) are refused, and so are the settings Play manages itself: `online-mode`, the whitelist, the port, `level-name` and RCON. Commands like `/difficulty` last only until the server restarts; to keep a setting, change it here. Game rules (`/gamerule`) are saved with the world.

### While you host: console, operators, restart
- **Server console:** the Play window shows the server's log as it runs. Type a command in the box below it (with or without the `/`) and press Enter; the server's answer appears in the log. ↑ and ↓ bring back earlier commands. Typing `stop` does the same as **Stop & save now**: the world is always saved and uploaded.
- **Operators:** everyone on the world's player list is made an operator each time the server starts, so you can use `/commands` in the game from any computer. A `deop` lasts until the next start.
- **Restart server** applies the changes waiting in your Server mods and Server settings folders without ending the session (Play asks first, as when hosting). Everyone is disconnected for about a minute. If the server doesn't start with the changes, they're undone, it starts as before, and they stay waiting in your folders.

### Adding a player
Do this when nobody is playing, with the Play window closed, on a computer that has pressed Play at least once:
```
java -jar dist/mc-handoff.jar add-player TheirMinecraftName
```
(Use the Java 25 `java`; on Windows, `"C:\Program Files\Eclipse Adoptium\jdk-25…\bin\java.exe"`.) It adds the name to the world's player list on GitHub and changes nothing else. The next time anyone hosts, the name is put on the whitelist. If someone is playing, it says so and changes nothing; just run it again later. Never edit the world repo by hand.

### History, snapshots and going back
- **The history on GitHub keeps the last 5 save points.** At the end of every session, Play drops older ones ("Finishing up…"), so the repo stays small; nobody has to do anything. Each computer's own copy is cleaned up too ("Tidying up…" at the start of Play).
- **The world's size on GitHub** is shown on the start screen of computers whose `local.properties` has `show_storage=true`. It turns orange at 1 GB (`world_size_warn_mb`): everything still works, but it's time to look at it.
- **Snapshots** keep older versions on one computer (the owner's laptop), taken whenever you like, with the Play window closed:
  ```
  java -jar dist/mc-handoff.jar snapshot
  ```
  It saves the latest saved world as one file in `~/MinecraftHandoff/snapshots/` (about the size of the world) and says how full the folder is (budget: `snapshot_budget_gb`, 10). It never deletes old ones.
- **Going back:** with the Play window closed and nobody playing:
  ```
  java -jar dist/mc-handoff.jar restore                  # lists the save points and snapshots
  java -jar dist/mc-handoff.jar restore <choice>         # says what it would do; changes nothing
  java -jar dist/mc-handoff.jar restore <choice> --yes   # does it
  ```
  `<choice>` is a save point (its 7-letter code) or a snapshot file. The player list stays as it is now. The version it replaces stays a save point, so a restore can be undone the same way.
- `java -jar dist/mc-handoff.jar status` shows who holds the world, its size and its save points.

## For developers

- **Build:** `powershell -ExecutionPolicy Bypass -File tool\build.ps1` (Windows) or `tool/build.sh`. Output: `dist/mc-handoff.jar`.
- **Test:** add `test`, plus an optional name filter, e.g. `tool\build.ps1 test Controller`. The tests use local bare git repos as GitHub and a FakeServer as Minecraft.
- **Docs:** [docs/STATUS.md](docs/STATUS.md) (where things stand), [docs/DECISIONS.md](docs/DECISIONS.md) (why), [docs/DESIGN.md](docs/DESIGN.md) (spec).
- **Rules:** Java 25, no external libraries. Every write to the world repo is a lease push of a fresh commit; session pushes are journaled first (`add-player`, `restore` and the history trim are idempotent instead, D-020, D-030, D-032). See [CLAUDE.md](CLAUDE.md).
