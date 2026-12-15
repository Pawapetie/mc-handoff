# Set up the desktop as a host

About 20 minutes. Do every step **on the desktop**. Tailscale is already set up there; just check its tray icon says **Connected**.

The commands go in **PowerShell**: press Start, type `powershell`, press Enter. Copy each block, paste it, and press Enter.

---

### 1. Install Git and Java 25
```powershell
winget install --id Git.Git -e --accept-source-agreements --accept-package-agreements
winget install --id EclipseAdoptium.Temurin.25.JDK -e --accept-source-agreements --accept-package-agreements
```
When both say *Successfully installed*, **close PowerShell and open a new one**, so it can find Git.

### 2. Make the desktop's GitHub key
```powershell
ssh-keygen -t ed25519 -C "mc-handoff desktop"
```
Press **Enter three times**: default file, then **no passphrase** twice. Play uploads in the background and can't type a passphrase.

Copy the public key:
```powershell
Get-Content "$env:USERPROFILE\.ssh\id_ed25519.pub" | Set-Clipboard
```
On **github.com**: your picture → **Settings** → **SSH and GPG keys** → **New SSH key**. Title: `mc-handoff desktop`. Paste, then **Add SSH key**.

Test it:
```powershell
ssh -T git@github.com
```
If it asks *"Are you sure you want to continue connecting?"*, check that the fingerprint shown is
`SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU`, then type `yes`.
Success looks like: *Hi Pawapetie! You've successfully authenticated…*

### 3. Get the Play tool
```powershell
git clone git@github.com:Pawapetie/mc-handoff.git C:\mc-handoff
```
Make a desktop shortcut: in File Explorer open `C:\mc-handoff\launchers\windows`, right-click **Play.cmd** → **Show more options** → **Send to** → **Desktop (create shortcut)**.

### 4. Settings for this computer
Check your RAM: **Settings → System → About → Installed RAM**. Pick the server memory:
**16 GB → `4G`** · **32 GB or more → `6G`** · less than 16 GB → `3G`.

Change `4G` below if needed, then run:
```powershell
$dir = "$env:USERPROFILE\MinecraftHandoff\state"
New-Item -ItemType Directory -Force $dir | Out-Null
[IO.File]::WriteAllText("$dir\local.properties", "# Per-machine settings for the Play tool`nmachine_name=Desktop`nserver_xmx=4G`nshow_storage=true`n")
```

### 5. Firewall: let in Tailscale only
Open PowerShell **as administrator**: Start → type `powershell` → **Run as administrator**. Then:
```powershell
$java = (Get-ChildItem "C:\Program Files\Eclipse Adoptium\jdk-25*\bin\java.exe" | Select-Object -Last 1).FullName
New-NetFirewallRule -DisplayName "Minecraft (Tailscale only)" -Direction Inbound -Program $java -Protocol TCP -LocalPort 25565 -RemoteAddress 100.64.0.0/10 -Action Allow -Profile Any
```
This lets in only devices on your Tailscale network, and only to Minecraft. (If Java is ever updated, run these two lines again.)

---

### 6. Test the hand-off: desktop → laptop → desktop
You need a **26.3** profile in the Modrinth App. Plain vanilla is fine until the world has mods.

**A. Desktop hosts**
1. Double-click **Play**, then press the **Play** button in its window. The first time, accept the **Minecraft EULA**. The first start downloads server files, so it takes about a minute.
2. If a **Windows Firewall** window about *OpenJDK Platform binary* appears anyway, leave *Private networks* ticked and click **Allow**. Then tell Claude, so it can tidy the rules up later.
3. When Play says **Hosting**, open Modrinth → Multiplayer → join **`localhost`**.
4. Place something you'll recognise (e.g. a dirt tower at spawn), then quit the game.
5. In the Play window click **Stop & save now**, or wait 5 minutes. Wait for **✅ Saved to GitHub — safe to leave**.

**B. Laptop hosts**
1. On the **laptop**, press Play. It should download your desktop session and host.
2. Optional check: press Play on the desktop. It should say the laptop is hosting and show its address.
3. On the desktop, join the address the laptop's Play window shows. Your tower should be there. Add to it, then quit.
4. On the laptop: **Stop & save now** → wait for **✅ Saved to GitHub — safe to leave**.

**C. Desktop hosts again**: as in A. Your additions from the laptop session should be there.

---

### If something goes wrong
Don't retry over and over. Note what the Play window says (the **Details** button shows more) and send Claude the newest file in
`%USERPROFILE%\MinecraftHandoff\state\logs\`. Also tell Claude your **Installed RAM**.

---

### One time: switch the desktop from the test world to the real world
Do this **once**, after Claude has set up the real world (`mc-world`). **Close the Play window first.** Then, in PowerShell:
```powershell
$d = "$env:USERPROFILE\MinecraftHandoff"
if (Test-Path "$d\state\session.journal") { "STOP: a session isn't finished. Press Play, let it finish, then run this again." } else {
  Rename-Item "$d\world" "world-test-old"
  $f = "$d\state\local.properties"
  $keep = Get-Content $f | Where-Object { $_ -notmatch '^world_repo_url=' }
  [IO.File]::WriteAllText($f, (($keep -join "`n") + "`n"))
  "Done. Press Play."
}
```
This keeps the test world as `world-test-old` (you can delete it later) and removes the test-world line from the settings. Then press **Play**: it updates itself, downloads the real world, and hosts it. The first start downloads the server files again, so it takes about a minute.

---

### One time: show the world's size on the start screen (tool 0.4.0)
On a desktop set up before 2026-12-13, add `show_storage=true` once. With the Play window closed, in PowerShell:
```powershell
$f = "$env:USERPROFILE\MinecraftHandoff\state\local.properties"
if (Select-String -Path $f -Pattern '^show_storage=' -Quiet) { "Already set." } else { [IO.File]::AppendAllText($f, "`nshow_storage=true`n"); "Done." }
```
The next Play shows "World on GitHub: about … of 1 GB" under the mods line. It turns orange at 1 GB; nothing breaks then, but tell Claude.
