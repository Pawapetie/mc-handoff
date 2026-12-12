# Play: a shared Minecraft world without a server

Two friends, one modded **Minecraft Java 26.3 / Fabric** world, and no always-on server. The world lives in a private GitHub repo. Whoever wants to play opens **Play** and presses the **Play** button:

- **Nobody is playing:** Play downloads the latest world, reserves it, starts the server and opens Minecraft. When everyone has left, it stops the server, uploads the world and says **"✅ Saved to GitHub — safe to leave"**.
- **Your friend is playing:** Play opens Minecraft and connects you to their server.
- **Your friend is saving:** Play waits and carries on by itself.
- **Your friend's computer went off mid-session:** Play explains, and lets you take over from the last saved world. Their unsaved session is kept as a backup on their computer.
- **Your own computer lost power mid-session:** next time, Play offers *Continue playing* (nothing is lost) or *Discard*.
- **You want different server mods:** click **Server mods** (or drop `.jar` files onto the Play window) and change the folder like any mods folder. The next time you host, Play lists your changes and asks before adding them (see below).

The reservation is a compare-and-swap push to GitHub, so two people can never host at once, even when both press Play at the same moment. The full design is in [docs/DESIGN.md](docs/DESIGN.md).

## What each computer needs (one-time)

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

### Adding a player
Do this when nobody is playing, with the Play window closed, on a computer that has pressed Play at least once:
```
java -jar dist/mc-handoff.jar add-player TheirMinecraftName
```
(Use the Java 25 `java`; on Windows, `"C:\Program Files\Eclipse Adoptium\jdk-25…\bin\java.exe"`.) It adds the name to the world's player list on GitHub and changes nothing else. The next time anyone hosts, the name is put on the whitelist. If someone is playing, it says so and changes nothing; just run it again later. Never edit the world repo by hand.

## For developers

- **Build:** `powershell -ExecutionPolicy Bypass -File tool\build.ps1` (Windows) or `tool/build.sh`. Output: `dist/mc-handoff.jar`.
- **Test:** add `test`, plus an optional name filter, e.g. `tool\build.ps1 test Controller`. The tests use local bare git repos as GitHub and a FakeServer as Minecraft.
- **Docs:** [docs/STATUS.md](docs/STATUS.md) (where things stand), [docs/DECISIONS.md](docs/DECISIONS.md) (why), [docs/DESIGN.md](docs/DESIGN.md) (spec).
- **Rules:** Java 25, no external libraries. Every write to the world repo is a lease push of a fresh commit; session pushes are journaled first (`add-player` is idempotent instead, D-020). See [CLAUDE.md](CLAUDE.md).
