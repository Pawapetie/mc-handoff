# Set up the friend's Mac (to host and to play)

**Part A** is for Pawapetie. **Part B** is for the friend, on their Apple Silicon MacBook.

> **Placeholders.** These aren't known yet. Replace them once they are:
> - `FRIEND_GITHUB_NAME`: the friend's GitHub username;
> - `FRIEND_TAILSCALE_LOGIN`: the login they use for Tailscale, as the admin console's **Users** page shows it;
> - `YOUR_TAILSCALE_LOGIN`: Pawapetie's, as the same page shows it.

> **This has never run on a real Mac.** Play.app and opening Minecraft through Prism have only been tested in pieces. If anything looks different from this page, stop and send the details (see *If something goes wrong*). Expect a fix or two.

The Mac goes **straight to the real world** (`mc-world`); there's no test-world phase.

---

## Part A: Pawapetie, before and during the friend's setup

### A1. GitHub: share the two repos
On github.com, open **mc-handoff** → **Settings** → **Collaborators** → **Add people** → `FRIEND_GITHUB_NAME`. Do the same for **mc-world**. Don't share `mc-world-test`.
The friend accepts both invitations in step B3.

### A2. Tailscale: invite the friend
[login.tailscale.com/admin](https://login.tailscale.com/admin) → **Users** → **Invite users** → the friend's email. They accept it in step B2.

### A3. Tailscale: let the friend reach Minecraft only
Do this **as soon as the friend appears on the Users page**. Until then, the tailnet still lets every member reach everything.

1. Open **Access controls**, which is the policy file editor.
2. **Delete the rule that lets everyone reach everything.** It's one of these:
   - `{"src": ["*"], "dst": ["*"], "ip": ["*"]}` inside `"grants"`;
   - `{"action": "accept", "src": ["*"], "dst": ["*:*"]}` inside `"acls"` (older files). If `"acls"` is then empty, delete it too.
3. Add the following. Keep `"ssh"` and anything else that's already there. If a `"grants"` list already exists, put the three rules into it instead of adding a second list.
   ```jsonc
   	"grants": [
   		// You: all your devices reach everything, including the friend's Mac when it hosts.
   		{"src": ["YOUR_TAILSCALE_LOGIN"], "dst": ["*"], "ip": ["*"]},
   		// The friend: only Minecraft (TCP 25565) on your devices.
   		{"src": ["FRIEND_TAILSCALE_LOGIN"], "dst": ["YOUR_TAILSCALE_LOGIN"], "ip": ["tcp:25565"]},
   		// Everyone: their own devices.
   		{"src": ["autogroup:member"], "dst": ["autogroup:self"], "ip": ["*"]},
   	],
   	// Checked on every save: Tailscale refuses a change that breaks one of these.
   	"tests": [
   		{"src": "FRIEND_TAILSCALE_LOGIN", "accept": ["YOUR_TAILSCALE_LOGIN:25565"],
   		 "deny": ["YOUR_TAILSCALE_LOGIN:22", "YOUR_TAILSCALE_LOGIN:445", "YOUR_TAILSCALE_LOGIN:25575"]},
   		{"src": "YOUR_TAILSCALE_LOGIN", "accept": ["FRIEND_TAILSCALE_LOGIN:25565", "YOUR_TAILSCALE_LOGIN:22"]},
   	],
   ```
4. **Save.** If the editor shows an error, don't force it: send Claude the exact error text. These rules weren't checked against Tailscale's current docs (Claude couldn't open them).

**No tags are needed** (D-028): the friend can reach only port 25565 on your devices, and nothing but Minecraft listens there. When the friend's Mac hosts, your devices reach it through your first rule.

### A4. Put the friend on the player list
The friend's Minecraft name is **`_MrChippy_`**. Do this **before their first Play**. The server's whitelist would otherwise refuse them, even on their own Mac.

Run it when nobody is playing, with the Play window closed. On the laptop, in PowerShell:
```powershell
cd "C:\Pi\Claude Projects\Minecraft_Server"
$java = (Get-ChildItem "C:\Program Files\Eclipse Adoptium\jdk-25*\bin\java.exe" | Select-Object -Last 1).FullName
& $java -jar dist\mc-handoff.jar add-player _MrChippy_
```
On the desktop, use `cd C:\mc-handoff` instead. Or ask Claude to run it.

Everyone on the list is also a server operator (D-026), so the friend can use `/commands` in the game.

---

## Part B: the friend, on the MacBook

This takes about 40 minutes; Apple's developer tools alone can take 10. You need:
- your Mac's password;
- a GitHub account;
- the Microsoft account you play Minecraft with (Game Pass);
- the invitation emails from Pawapetie (Tailscale and GitHub).

The commands go in **Terminal**: press **⌘ Space**, type `Terminal`, press **Return**. Copy each block, paste it with **⌘V**, and press **Return**.

### B1. Install Git and Java 25
**Git** comes with Apple's command line developer tools:
```zsh
xcode-select --install
```
A window asks to install them: click **Install**, agree, and wait until it says it's done. If Terminal says they're *already installed*, that's fine.

**Java 25:** open [adoptium.net (Temurin 25, macOS, aarch64)](https://adoptium.net/temurin/releases/?os=mac&arch=aarch64&package=jdk&version=25). Download the **.pkg** for **macOS · aarch64 · JDK · 25**, open it and click through the installer.

Check both:
```zsh
git --version
/usr/libexec/java_home -v 25+
```
The first line should print a git version. The second should print a folder whose name contains `temurin-25`. If it says *Unable to find any JVMs*, Java 25 isn't installed yet.

### B2. Tailscale
1. Open the invitation email from Tailscale and accept it.
2. Install **Tailscale** from the Mac App Store (or [tailscale.com/download](https://tailscale.com/download)). Open it and sign in with the **same account** you accepted the invitation with. When macOS asks to add a VPN configuration, click **Allow**.
3. Click the Tailscale icon in the menu bar. It should show you connected to Pawapetie's network. If it lists more than one network, choose Pawapetie's.

### B3. GitHub: this Mac's key, and the invitations
**Make the key:**
```zsh
ssh-keygen -t ed25519 -C "mc-handoff mac"
```
Press **Return three times**: the default file, then **no passphrase** twice. Play uploads in the background and can't type a passphrase.
If it says the file *already exists*, type `n` and press Return to keep your existing key. If that key has a passphrase, ask Pawapetie for help.

**Copy the key:**
```zsh
pbcopy < ~/.ssh/id_ed25519.pub
```
On **github.com**: your picture → **Settings** → **SSH and GPG keys** → **New SSH key**. Title: `mc-handoff mac`. Paste it with **⌘V**, then click **Add SSH key**.

**Test it:**
```zsh
ssh -T git@github.com
```
If it asks *"Are you sure you want to continue connecting?"*, check that the fingerprint shown is
`SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU`, then type `yes`.
Success looks like: *Hi (your GitHub name)! You've successfully authenticated…*

**Accept Pawapetie's two invitations,** **mc-handoff** and **mc-world**. Use the emails from GitHub, or open
[github.com/Pawapetie/mc-handoff/invitations](https://github.com/Pawapetie/mc-handoff/invitations) and
[github.com/Pawapetie/mc-world/invitations](https://github.com/Pawapetie/mc-world/invitations).

### B4. Prism Launcher and your Minecraft
1. Download **Prism Launcher** for macOS from [prismlauncher.org](https://prismlauncher.org). Open the download and drag **Prism Launcher** into **Applications**, then open it from there.
2. **Sign in:** in Prism, **Accounts** (top right) → **Manage Accounts** → **Add Microsoft**. Use your Game Pass Microsoft account.
   - **Send Pawapetie your Minecraft name** from the account list. Step A4 needs it before your first Play.
   - If Prism says the account doesn't own *Minecraft: Java Edition*, stop here and tell Pawapetie.
3. **Make the instance:** **Add Instance** (top left):
   - Name: **`SharedWorld`**, exactly like that, with no space;
   - Version: **26.3**;
   - Mod loader: **Fabric**, version **0.20.1**, the version the world uses.

   Click **OK**.
4. Try it: select **SharedWorld** and click **Launch**. If Prism asks about Java, choose the **25** it found, or let it download one. Quit once you reach the title screen.

The server's mods all run on the server only, so your game needs nothing extra. Your own mods (Sodium, a minimap, shaders…) are up to you: add them to **SharedWorld** as you like.

### B5. Get the Play tool
```zsh
git clone git@github.com:Pawapetie/mc-handoff.git ~/mc-handoff
open -R ~/mc-handoff/launchers/macos/Play.app
```
Finder opens with **Play** selected. **Drag it onto the Dock** to make a shortcut there.

**Don't move Play out of that folder**, not even to Applications: it needs the files around it. Keep `mc-handoff` in your home folder as above, not in Documents, Desktop or iCloud Drive.

### B6. Settings for this computer
Check the memory: Apple menu → **About This Mac** → **Memory**. Pick the server's memory:
**8 GB → `3G`** · **16 GB → `4G`** · **24 GB or more → `6G`**.

Change `4G` below if needed, then paste the whole block:
```zsh
mkdir -p ~/MinecraftHandoff/state
APP="/Applications/Prism Launcher.app"
EXE="$APP/Contents/MacOS/$(defaults read "$APP/Contents/Info" CFBundleExecutable)"
printf '# Per-machine settings for the Play tool\nmachine_name=MacBook\nserver_xmx=4G\nprism_exe=%s\nprism_instance=SharedWorld\n' "$EXE" > ~/MinecraftHandoff/state/local.properties
[ -x "$EXE" ] && echo "OK: Prism found" || echo "PROBLEM: Prism isn't in Applications"
[ -f ~/Library/"Application Support"/PrismLauncher/instances/SharedWorld/mmc-pack.json ] && echo "OK: SharedWorld found" || echo "PROBLEM: SharedWorld instance not found"
```
Both lines should start with **OK**. If one says **PROBLEM**, Play still works but can't open Minecraft for you: send Pawapetie what it printed.

---

### B7. Your first game, and the hand-off test
**Check with Pawapetie first:** your Minecraft name must be on the list (step A4), and nobody should be playing.

**A. Your Mac hosts**
1. Click **Play** in the Dock, then the **Play** button in its window. The first time:
   - accept the **Minecraft EULA**;
   - it downloads the world and the server files, so give it a minute or two.
2. macOS may ask you some questions:
   - *"Play" can't be opened*: Apple menu → **System Settings** → **Privacy & Security**. Scroll down, click **Open Anyway** next to Play, and click Play again.
   - *Do you want the application "java" to accept incoming network connections?*: click **Allow**. That's how Pawapetie joins you.
   - *… would like to find devices on your local network*: click **Allow**.
3. When Play says **Hosting**, Prism opens Minecraft and joins by itself.
   If it doesn't: open Prism, launch **SharedWorld**, then **Multiplayer** → **Direct Connection** → `localhost`.
4. Play for a bit. Build something you'll recognise, then quit the game.
5. In the Play window, click **Stop & save now**, or wait 5 minutes. Wait for **✅ Saved to GitHub — safe to leave**.

**B. Pawapetie hosts, you join**
1. Pawapetie presses Play on their computer and waits for **Hosting**.
2. Press **Play** on your Mac. It should say Pawapetie's computer is hosting, and open Minecraft connected to it. Your build from A should be there.
3. Quit when you're done. Pawapetie's computer does the saving.

**C. Your Mac hosts, Pawapetie joins**
1. Press **Play**, as in A.
2. The Play window shows **Your friend joins at: 100.…**. Pawapetie joins that address.
3. When you're both done: **Stop & save now** → wait for **✅ Saved to GitHub — safe to leave**.

---

### Every time you host
- **Keep the MacBook plugged in, with the lid open,** until Play says **safe to leave**. Play keeps the Mac awake, but closing the lid still puts it to sleep. Until the upload is done, today's progress exists only on your Mac.
- If Pawapetie presses Play while you host, they join you.
- If the Mac went to sleep mid-session, open it and press Play: it explains what happened and what to do. If it slept for more than 15 minutes, Pawapetie may have taken over the world; your session is then kept as a backup on your Mac, not lost.
- **Server mods** and **Server settings** are buttons in the Play window. The README explains them.

### If something goes wrong
Don't retry over and over. Note what the Play window says (the **Details** button shows more), then send Pawapetie the newest file in the logs folder. This opens it:
```zsh
open ~/MinecraftHandoff/state/logs
```
If clicking Play opens **no window at all**, run this and send Pawapetie everything it prints:
```zsh
~/mc-handoff/launchers/macos/Play.app/Contents/MacOS/play
```
