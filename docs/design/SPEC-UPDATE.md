# HomelabInv – Self-Update Spec

Dec 6, 2026

## 1. Overview

HomelabInv checks its GitHub repository for new releases and updates itself. The desktop app asks the user and restarts into the new version. The CLI updates when told to. Print agents update unattended in a quiet window. Every download is checked against a signed manifest before anything is replaced.

This is an add-on to **HomelabInv – Build Spec** (the main spec). Save it as `SPEC-UPDATE.md` next to `SPEC.md`, and build it as phase 11, after packaging (main spec 16.4).

### What updates, and how

| Program | Who decides | How it is replaced |
| --- | --- | --- |
| Desktop app (Swing) | The user clicks **Update and restart** | The new app folder is unpacked next to the old one. A small swap script waits for the app to exit, swaps the folders, and starts the new version. |
| CLI (`inv`) | `inv update` | The new jar is downloaded next to the old one, and a link or file is switched to it. |
| Print agent (`inv agent`) | Automatic, within rules (5.3) | Same jar switch, then the agent exits and its service manager restarts it on the new jar. |

### Rules (MUST)

- The source of truth is **GitHub Releases** of one repository, default `buba0/homelabinv` (setting `update.repo`).
- Only signed releases are installed. The app holds an Ed25519 public key. Each release has a manifest signed with the matching private key, which lives only in a GitHub Actions secret.
- Never downgrade, unless the user explicitly asks for a rollback (7.4).
- The previous version is kept, so a broken update can be undone.
- The database schema is never changed by an ordinary client during an update. Migrations follow section 6.
- Updating needs outgoing HTTPS to `api.github.com` and GitHub's download hosts. Nothing listens for incoming connections, so the main spec's "no server" rule still holds.

### Changes to the main spec

- **15.2 Linux desktop**: the main install becomes a per-user tar.gz in `~/.local/share/homelabinv/` (4.2). A self-updating app needs a folder the user can write to, and a `.deb` in `/opt` is owned by root. The `.deb` stays as an option, and it updates through the package manager (4.5).
- **15.2 Windows desktop**: the main install becomes a zip + `install.ps1` into `%LOCALAPPDATA%\HomelabInv\` (4.2), so no admin rights are needed and nothing else (like an MSI repair) touches the files the updater swaps. The MSI stays as an option, and it updates by running the new MSI (4.5).
- **15.2 macOS**: the main install is the zip, unpacked into `~/Applications/HomelabInv/`. The `.dmg` stays as an option.
- **15.3 Agent on Linux**: `/opt/homelabinv` is owned by the `homelabinv` service user, so the agent can replace its own jar.
- **New dependency**: Apache Commons Compress (tar.gz with Unix file modes) and `org.semver4j:semver4j`.

## 2. Publishing a release on GitHub

A release is made by pushing a version tag. GitHub Actions builds every asset, writes and signs the manifest, and publishes the GitHub Release. Nothing is uploaded by hand.

### 2.1 Versions and tags

- Semantic versioning: `MAJOR.MINOR.PATCH`, tag `v1.4.2`.
- Pre-releases: `v1.5.0-beta.1`, `v1.5.0-rc.1`. Published as GitHub pre-releases, offered only on the `beta` channel (3.4).
- The build reads the version from the tag (`git describe --tags --exact-match`) and writes it into `core/src/main/resources/version.properties` (`version`, `commit`, `built_at`). `AppVersion.current()` reads that file. A build from an untagged commit gets `0.0.0-dev+<commit>` and never updates itself.
- Meaning of each part for updates:
  - **PATCH** = bug fixes, no schema change. Agents may install it unattended.
  - **MINOR** = features. May add an expand-only migration (6.2).
  - **MAJOR** = may need a contract migration or manual steps. Never installed unattended.

### 2.2 Release assets

Example for `v1.4.2`:

| Asset | Used by |
| --- | --- |
| `homelabinv-desktop-1.4.2-linux-x64.tar.gz` | Linux desktop update and first install (the jpackage **app-image**, not the `.deb`) |
| `homelabinv-desktop-1.4.2-linux-aarch64.tar.gz` | Same, for ARM64 desktops |
| `homelabinv-desktop-1.4.2-windows-x64.zip` | Windows desktop update (app-image) |
| `homelabinv-desktop-1.4.2-macos-aarch64.zip` | macOS desktop update (the `.app` bundle) |
| `homelabinv-desktop-1.4.2-macos-x64.zip` | Intel Macs |
| `homelabinv-1.4.2-x64.msi` · `homelabinv-1.4.2.dmg` · `homelabinv_1.4.2_amd64.deb` | First install only |
| `homelabinv-cli-1.4.2.jar` | CLI and agents on every OS |
| `update-manifest.json` | Read by the updater (2.3) |
| `update-manifest.json.sig` | Ed25519 signature of the manifest file, base64 |
| `SHA256SUMS` | For humans checking by hand (`sha256sum -c`) |

Asset names MUST follow this pattern exactly. The updater finds its asset through the manifest, not by name, but people rely on the names.

### 2.3 The update manifest

One JSON file per release. The updater trusts only what is in a manifest whose signature checks out.

```json
{
  "format": 1,
  "version": "1.4.2",
  "channel": "stable",
  "released_at": "2026-12-06T10:15:00Z",
  "schema_version": 7,
  "min_schema_version": 6,
  "min_update_from": "1.2.0",
  "critical": false,
  "agent_auto_update": true,
  "notes_markdown": "### Fixed\n- DYMO labels cut off on 9 mm tape\n- Rack drag ignored rear-only items",
  "assets": [
    { "name": "homelabinv-desktop-1.4.2-linux-x64.tar.gz", "kind": "desktop_image",
      "os": "linux", "arch": "x64", "size": 61234567,
      "sha256": "3f1c…e9a0" },
    { "name": "homelabinv-desktop-1.4.2-windows-x64.zip", "kind": "desktop_image",
      "os": "windows", "arch": "x64", "size": 63345678, "sha256": "…" },
    { "name": "homelabinv-desktop-1.4.2-macos-aarch64.zip", "kind": "desktop_image",
      "os": "macos", "arch": "aarch64", "size": 64456789, "sha256": "…" },
    { "name": "homelabinv-cli-1.4.2.jar", "kind": "cli_jar",
      "os": "any", "arch": "any", "size": 38123456, "sha256": "…" }
  ]
}
```

| Field | Meaning |
| --- | --- |
| `format` | Manifest format version. The updater refuses formats it doesn't know. |
| `schema_version` | The Flyway schema version this release expects (main spec 15.5). |
| `min_schema_version` | Oldest schema this release can still run against read-write. Used during a staged rollout (6.2). |
| `min_update_from` | Oldest installed version that may jump straight to this one. Older installs must first update to the version named in `notes_markdown`, or reinstall. |
| `critical` | `true` = security or data-loss fix. Desktop shows a red banner and can't snooze it for more than a day. |
| `agent_auto_update` | `false` = agents must not install this release unattended, even if it's a patch. |
| `notes_markdown` | Shown in the update dialog. Rendered the same way as notes (main spec 9.1). |

### 2.4 Signing

- **Key pair**: Ed25519, made once on a trusted machine:

```bash
openssl genpkey -algorithm ed25519 -out update-signing-key.pem
openssl pkey -in update-signing-key.pem -pubout -out update-signing-pub.pem
```

- The **private key** goes into the GitHub Actions secret `UPDATE_SIGNING_KEY` (the PEM text), plus an offline backup (e.g. a password manager). It is never committed.
- The **public key** is committed as `core/src/main/resources/update/update-signing-pub.pem` and compiled into every build.
- CI signs the exact manifest bytes:

```bash
openssl pkeyutl -sign -inkey key.pem -rawin -in update-manifest.json \
  | base64 -w0 > update-manifest.json.sig
```

- The app verifies with the JDK's built-in EdDSA: `Signature.getInstance("Ed25519")`, with the public key loaded from the PEM via `X509EncodedKeySpec` and `KeyFactory.getInstance("Ed25519")`. No extra library is needed.
- **Key rotation** (MAY): the app can hold a list of public keys. A release signed with a new key is accepted if it is signed by any key in the list. A rotation release ships the new key in its list, before the old key is retired.

### 2.5 CI workflow (`.github/workflows/release.yml`)

Runs on `push` of tags matching `v*`.

1. **build** job, matrix `ubuntu-latest` (x64), `ubuntu-24.04-arm` (aarch64), `windows-latest`, `macos-latest` (aarch64), `macos-13` (x64): set up Temurin 21, run `./gradlew build` (all tests), then `jpackage --type app-image` and pack it as tar.gz or zip. Installers (`.deb`, `.msi`, `.dmg`) are built on their OS. The CLI jar is built once on Ubuntu. Each job uploads its files as workflow artifacts.
2. **publish** job (needs all build jobs): download the artifacts, run `./gradlew generateUpdateManifest` (a Gradle task that hashes each file and writes the manifest; `schema_version` = the highest `V<n>__` migration number), sign it (2.4), write `SHA256SUMS`, then create the GitHub Release with `gh release create v1.4.2 --title "HomelabInv 1.4.2" --notes-file notes.md <files>` (`--prerelease` when the tag has `-beta`/`-rc`).
3. The release notes for `notes_markdown` come from `CHANGELOG.md`: the section for that version, cut out by the Gradle task.
4. If any step fails, nothing is published. A release without a valid signed manifest is ignored by every client anyway.

## 3. Checking for updates

One check result is shared by every machine through the database, so the whole homelab asks GitHub at most a few times a day. This matters because GitHub allows only 60 unauthenticated API calls per hour per public IP, and all your machines share one IP.

### 3.1 When checks happen

| Program | When |
| --- | --- |
| Desktop | At start, then every 6 hours while open (± 30 min random jitter). Also on **Help → Check for updates**. |
| Agent holding the scheduler lock | Every 6 hours (± 30 min) |
| Other agents | Read the shared result only. They never call GitHub themselves. |
| CLI | `inv update check` always checks. Other commands read the shared result, and only if it is older than 24 h do they check (once a day at most). |

**Shared cache**: the `settings` row `update.cache` holds `{checked_at, channel, etag, latest_version, manifest_json, manifest_sig, error}`. A program checks GitHub only if the cache is older than 6 hours, or the user asked. After a check it writes the row back. Two machines checking at the same moment is harmless.

### 3.2 GitHub API calls

All through `java.net.http.HttpClient` (HTTP/2, connect timeout 10 s, request timeout 30 s, redirects followed by the code in 7.2, not automatically).

Headers on every API call:

```text
Accept: application/vnd.github+json
X-GitHub-Api-Version: 2022-11-28
User-Agent: HomelabInv/1.4.1 (desktop; linux x64)
If-None-Match: <etag from the cache>          (when present)
Authorization: Bearer <token>                 (only if update.github_token is set)
```

| Channel | Request | Picks |
| --- | --- | --- |
| `stable` | `GET https://api.github.com/repos/{repo}/releases/latest` | The latest non-draft, non-pre-release |
| `beta` | `GET https://api.github.com/repos/{repo}/releases?per_page=10` | The highest version among non-draft releases, pre-releases included |

Then:

1. `304 Not Modified` → nothing new. Update `checked_at` only.
2. `200` → find the assets named `update-manifest.json` and `update-manifest.json.sig` in the release's `assets[]`. Download both (7.2). A release without them is skipped (logged as `release vX has no manifest`).
3. Verify the signature (2.4). Parse the manifest. Check `manifest.version` equals the tag without the `v`. Any failure → store the error in the cache, offer nothing.
4. Store the result in `update.cache`.

**Private repository**: if `buba0/homelabinv` is private, unauthenticated calls return 404. Set `update.github_token` to a **fine-grained personal access token** with only *Contents: Read-only* on that one repository. Asset downloads then use the API asset URL `https://api.github.com/repos/{repo}/releases/assets/{id}` with `Accept: application/octet-stream`, instead of `browser_download_url`. The token is stored in the `settings` table, so anyone with database access can read it. It can only read this one repo.

**Rate limit**: if a response has `X-RateLimit-Remaining: 0` or status 403/429, store `X-RateLimit-Reset` and don't call again before that time. Show "GitHub rate limit reached, next check at 14:20" in **Help → Check for updates**.

### 3.3 Deciding whether an update is offered

Compare with a SemVer library (`org.semver4j:semver4j`), never with string comparison.

An update is offered when **all** of these hold:

1. `manifest.version` > the running version (SemVer order, so `1.10.0` > `1.9.3` and `1.5.0` > `1.5.0-rc.1`).
2. The running version ≥ `min_update_from`. If not, show "Too old to update directly. Download the installer for 1.4.2" with a link to the release page (opened with `Desktop.browse()`).
3. The manifest has an asset for this program and platform: `desktop_image` for this `os` + `arch` (from `System.getProperty("os.name")` / `"os.arch"`, normalised: `amd64` → `x64`, `aarch64`/`arm64` → `aarch64`), or `cli_jar` for the CLI and agents.
4. The user hasn't chosen **Skip this version** for this version (desktop only, stored per user in `ui-state.json`).
5. The install can be updated in place (4.2). If not, offer the manual route instead (4.5).

### 3.4 Channels

- `stable` (default) and `beta`. Setting `update.channel` in the `settings` table applies to all machines. A desktop can override it for itself in `ui-state.json`, and agents always use the shared setting.
- Switching from beta to stable never downgrades. You stay on the beta until a stable release is newer.

### 3.5 Turning it off

- `update.enabled = false` stops all checks on every machine (e.g. a homelab with no internet).
- Offline installs can still update by hand: `inv update apply --from-dir /mnt/usb/homelabinv-1.4.2/`. This reads the manifest, signature and assets from a folder instead of GitHub, with the same verification.

## 4. Desktop update flow

The desktop app downloads the new version in the background, then restarts into it with one click. A small swap script does the actual folder swap after the app has exited, and puts the old version back if the new one fails to start.

### 4.1 What the user sees

1. A check finds `1.4.2`. A green badge **Update 1.4.2** appears in the status bar (red, with a banner, if `critical`).
2. Clicking it opens the **Update** dialog: current → new version, release date, download size, the release notes (rendered Markdown), and three buttons:
   - **Update and restart**: download now, then restart when ready.
   - **Later**: hide the badge for 24 hours.
   - **Skip this version**: never offer 1.4.2 again (not available when `critical`).
3. The download runs in the background with a progress bar in the status bar and a **Cancel** button. The app stays usable.
4. When the download is verified and unpacked: "HomelabInv 1.4.2 is ready" with **Restart now** and **When I close the app**.
5. **Restart now** first checks for unsaved forms (asks to save or discard, like closing the app does) and waiting scans (main spec 7.6; it refuses until they're sent). Then it starts the swap script and exits.
6. The new version opens and shows a one-time message: "Updated to 1.4.2 – What's new". The link opens the notes.
7. **Help → About** shows the version, the previous version, and **Roll back to 1.4.1** (7.4).

Setting `update.desktop_auto_download` (default true): download in the background as soon as an update is found, so step 2 jumps straight to "ready". The restart always waits for the user.

### 4.2 Install layout (MUST)

The updater only works on an install it manages, a **managed layout**: a base folder the user can write to, holding the app in a folder called `app`.

| OS | Base folder | App folder | Start entry |
| --- | --- | --- | --- |
| Linux | `~/.local/share/homelabinv/` | `app/` (jpackage app-image: `bin/HomelabInv`, `lib/`) | `~/.local/share/applications/homelabinv.desktop` with `Exec=<base>/app/bin/HomelabInv`, and a symlink `~/.local/bin/homelabinv` |
| Windows | `%LOCALAPPDATA%\HomelabInv\` | `app\` (`HomelabInv.exe`, `app\`, `runtime\`) | Start Menu shortcut to `<base>\app\HomelabInv.exe` |
| macOS | `~/Applications/HomelabInv/` | `HomelabInv.app` | The bundle itself (Finder, Launchpad, Dock) |

Next to the app folder, the updater uses: `app.new` (unpacked new version), `app.old` (previous version, kept for rollback), `updates/` (downloads), `update-status.json` (4.4) and `update.log`. On macOS the same names carry `.app` (`HomelabInv.app.new`, `HomelabInv.app.old`).

**First install**: the tar.gz and zip contain the app folder plus `install.sh` / `install.ps1` / `install-macos.sh`. These copy it into the base folder and create the start entry. They can be run again to repair.

**Detecting the layout** (`InstallLayout.detect()`): read the system property `jpackage.app-path` (jpackage sets it to the launcher's path). Walk up to the folder named `app` (or `HomelabInv.app`). Managed if its parent folder is writable. Anything else (`.deb` in `/opt`, MSI, `.dmg` in `/Applications`, or running `java -jar` from a build) is **unmanaged** → manual route (4.5).

### 4.3 Download, verify, unpack

Runs in a background thread (`SwingWorker`), never on the EDT.

1. **Space check**: free space in the base folder ≥ 3 × the asset size. Else: "Not enough disk space (need 190 MB)".
2. **Download** to `updates/<version>/<asset>.part`, computing SHA-256 while streaming (`DigestInputStream`). If a `.part` file is already there, resume with an HTTP `Range` header and rehash it from the start.
3. **Verify**: the size and SHA-256 must match the manifest entry. Then rename `.part` to the final name. A mismatch deletes the file and reports "Download corrupted, try again". After 3 failures the version is marked failed until the next check.
4. **Unpack** into a fresh `app.new` (delete any old one first):
   - tar.gz via Commons Compress, keeping Unix modes (so `bin/HomelabInv` and `runtime/bin/java` stay executable).
   - zip via `java.util.zip`. On macOS, restore the executable bit on `Contents/MacOS/*` and `Contents/runtime/Contents/Home/bin/*`.
   - **Zip-slip guard**: refuse any entry whose resolved path is outside `app.new`. Refuse symlinks pointing outside it.
5. **Sanity check** the unpacked app: the launcher exists and is executable, and `app.new/.../version.properties` (inside the app jar) says the expected version. Read it with `ZipFile`, without starting the app.
6. Write `update-status.json`: `{"phase": "ready", "from": "1.4.1", "to": "1.4.2", "ready_at": "…"}`.

### 4.4 The swap script

The running app can't replace its own folder (on Windows the files are locked). So it copies a swap script from its resources to a temp file, starts it detached, and exits.

- Linux/macOS: `update/swap.sh`, started with `ProcessBuilder("/bin/sh", script, base, pid, newVersion, appName)` and stdio redirected to `update.log`.
- Windows: `update/swap.ps1`, started with `powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File swap.ps1 <base> <pid> <newVersion>`.

What the script does, in order:

1. Wait for the old process (`pid`) to exit, polling every 0.5 s, up to 60 s. Still running → give up, leave everything as it was, exit 10.
2. Delete `app.old` if it exists.
3. Rename `app` → `app.old`, then `app.new` → `app`. On Windows, retry each rename up to 10 times, 1 s apart (antivirus scanners briefly lock new files). If the second rename fails, rename `app.old` back to `app` and exit 11.
4. macOS only: `xattr -dr com.apple.quarantine <app>` (harmless if not set).
5. Write `update-status.json` phase `swapped`, then start the new app with `--post-update 1.4.2` (Linux: `nohup <base>/app/bin/HomelabInv --post-update 1.4.2 &`; macOS: `open -n <base>/HomelabInv.app --args --post-update 1.4.2`; Windows: `Start-Process <base>\app\HomelabInv.exe -ArgumentList '--post-update','1.4.2'`).
6. **Health check**: wait up to 120 s for `update-status.json` to say phase `ok`. The new app writes `ok` once its main window is showing and it has connected to MySQL (or reached the connect wizard, if the database is down, which is not the app's fault).
7. If the new process exits before writing `ok`, or 120 s pass: **roll back**. Rename `app` → `app.failed`, `app.old` → `app`, write phase `rolled_back` with the reason, and start the old app with `--update-failed 1.4.2`. The old app then shows "Update to 1.4.2 failed and was undone" and the last 50 lines of `update.log`, and marks 1.4.2 as failed so it isn't offered again until a newer version appears.

**When I close the app**: the same script runs at normal exit. In step 5 it starts the new app with `--post-update 1.4.2 --verify-only`. In that mode the app runs its start-up checks (load config, load Swing and Nimbus headless-safe parts, connect to MySQL, check the schema version) without opening a window, writes `ok` and exits with code 0. Steps 6 and 7 work as above, so a broken update is undone before the user next opens the app.

### 4.5 Manual route (unmanaged installs)

The dialog says why an in-place update isn't possible and offers the right action:

| Install | Action offered |
| --- | --- |
| `.deb` in `/opt` | **Download .deb** to `~/Downloads`, then show the command `sudo apt install ~/Downloads/homelabinv_1.4.2_amd64.deb` with a **Copy** button. Also a hint to switch to the tar.gz install so updates are one click. |
| MSI | **Download and install**: saves the `.msi`, verifies its SHA-256 against the manifest (it must be listed there), runs `msiexec /i <file> /passive`, and exits the app. |
| `.dmg` in `/Applications` | **Download .dmg** and open it in Finder, with "Drag HomelabInv to Applications to replace the old version". |
| Running from a jar or IDE | Only shows that a new version exists, with a link to the release page. |

## 5. CLI and print agent updates

The CLI and the agent share one jar. An update downloads the new jar next to the old one, tests it, and switches a one-line pointer file to it. The old jar stays, so going back is one line again.

### 5.1 Jar layout (MUST)

Same on every OS:

```text
<base>/                      Linux agent: /opt/homelabinv/   personal CLI: ~/.local/share/homelabinv-cli/
├─ inv                       launcher (sh)       ─┐ read current.txt, run java -jar lib/<that jar>
├─ inv.cmd                   launcher (Windows)  ─┘
├─ current.txt               one line: homelabinv-cli-1.4.2.jar
├─ previous.txt              one line: homelabinv-cli-1.4.1.jar
├─ update-status.json        agent health check (5.4)
└─ lib/
   ├─ homelabinv-cli-1.4.1.jar
   └─ homelabinv-cli-1.4.2.jar
```

- A pointer file (not a symlink) works the same on Windows, where symlinks need extra rights.
- `current.txt` is replaced atomically: write `current.txt.tmp`, then `Files.move(tmp, current, ATOMIC_MOVE, REPLACE_EXISTING)`.
- A running JVM keeps using the jar it started with, so switching is safe while `inv` commands run.
- Only the current and previous jars are kept. Older ones are deleted after a successful update.
- This changes main spec 15.3: the systemd unit's `ExecStart` becomes `/opt/homelabinv/inv agent --name pi-dymo`, and WinSW / launchd also run the launcher, not `java -jar` directly.

**Launcher logic** (`inv`, sh; `inv.cmd` does the same in batch):

```sh
#!/bin/sh
BASE="$(cd "$(dirname "$0")" && pwd)"
JAR="$(cat "$BASE/current.txt")"
# agent rollback guard, see 5.4
if [ "$1" = "agent" ] && [ -f "$BASE/update-status.json" ]; then
  "$BASE/update-guard.sh" "$BASE" || JAR="$(cat "$BASE/current.txt")"
fi
exec java ${HLINV_JAVA_OPTS:-} -jar "$BASE/lib/$JAR" "$@"
```

### 5.2 Interactive CLI (`inv update`)

| Command | What it does |
| --- | --- |
| `inv update check` | Check GitHub now (3.2), print current and latest version, release date and notes. Exit 0 if up to date, 8 if an update is available. |
| `inv update apply [--version 1.4.2] [--yes]` | Show the notes and ask "Install 1.4.2? \[y/N\]" (`--yes` skips it, for scripts). Then download, verify, smoke-test and switch (5.3). |
| `inv update apply --from-dir <dir>` | Offline update from a folder holding the manifest, signature and jar (3.5). |
| `inv update rollback` | Swap `current.txt` and `previous.txt`. |
| `inv update status` | Installed version, previous version, channel, last check time and result, rate-limit state. |

- Once a day at most, any other command prints one line on **stderr** when an update is known from the shared cache: `HomelabInv 1.4.2 is available (you have 1.4.1). Run: inv update apply`. Never with `--json` or `--quiet`.
- The CLI updates its own install only. On a machine where the CLI and an agent share one base folder, `inv update apply` also updates the agent, and prints "The agent will restart on the new version" (it signals it as in 5.3 step 6).

### 5.3 Jar update steps (CLI and agent)

1. Read the shared check result (or check, for `inv update check`/`apply`). Pick the manifest's `cli_jar` asset.
2. Download to `lib/homelabinv-cli-1.4.2.jar.part` with SHA-256 while streaming, then verify size + hash and rename (same as 4.3).
3. **Smoke test**: run `java -jar lib/homelabinv-cli-1.4.2.jar --version` as a child process with a 30 s timeout. It must exit 0 and print exactly `1.4.2`.
4. Write `previous.txt` = the old jar name, then switch `current.txt` to the new jar (atomic, 5.1).
5. For the CLI: done. Print "Updated to 1.4.2".
6. For the agent: write `update-status.json` = `{"phase": "switched", "from": "1.4.1", "to": "1.4.2", "attempts": 0}`, set its `agents` row to `update_state = 'restarting'`, finish any job it is printing, then exit with code **75**. The service manager restarts it on the new jar: systemd `Restart=always`, WinSW `<onfailure action="restart" delay="5 sec"/>`, launchd `KeepAlive`.

### 5.4 Agent rules: when it updates by itself

Setting `update.agent_mode`: `off`, `notify` (only reports "update available" in the Agents tab), or `auto` (default).

In `auto`, an agent installs a release on its own only when **all** of these hold:

1. `manifest.agent_auto_update` is true and the new version has the **same MAJOR** number.
2. `manifest.schema_version` equals the database's current schema version, so no migration is waiting (section 6).
3. The release is at least `update.agent_delay_hours` old (default 24), so desktops meet any problem first.
4. The local time (`display_timezone`) is inside `update.agent_window` (default `03:00-05:00`). Each agent picks a random minute inside the window, so they don't all restart at once.
5. It is idle: no claimed job, and no queued job for its printers in the last 2 minutes.

**Update now**: in the desktop's Labels → Agents tab, an admin can click **Update now** on an agent. That sets `agents.update_requested = TRUE`. The agent picks it up within 60 s and skips rules 3 and 4 (still needs 1, 2 and 5, and MAJOR updates are allowed this way).

**Health check and rollback for agents**: no person is watching, so the launcher guards it.

- `update-guard.sh` / the batch equivalent runs before the agent starts. If `update-status.json` says `switched`, it adds 1 to `attempts`. If `attempts` reaches **4** (three failed starts), it swaps `current.txt` with `previous.txt`, writes phase `rolled_back`, and returns non-zero so the launcher reads the old jar.
- The new agent writes phase `ok` after it has registered in `agents`, sent its first heartbeat and opened its printer connections. It then sets `update_state = NULL` and its new `version`.
- After a rollback, the old agent sets `update_state = 'failed:1.4.2'`, raises an `agent_update_failed` notification (main spec 13.1), and won't auto-install 1.4.2 again. A newer release or **Update now** clears this.

**Agents tab** columns (desktop): name, OS, version, last seen, update state (`up to date`, `update available`, `waiting for window`, `restarting`, `failed: 1.4.2`), and the **Update now** button.

**Schema addition** (new migration in the main spec): `ALTER TABLE agents ADD update_requested BOOLEAN NOT NULL DEFAULT FALSE, ADD update_state VARCHAR(40) NULL;`

## 6. Database migrations during updates

Many machines share one database but update at different times. So a release that changes the schema is rolled out in a fixed order: **back up → migrate once → clients update**. Old clients keep working in the meantime wherever the change allows it.

### 6.1 Two numbers decide compatibility

- Each build knows its **`schema_version`** (the highest Flyway `V<n>` it ships) and its **`min_schema_version`** (the oldest schema it can still write to safely). Both are compiled into `version.properties` and copied into the manifest.
- The database stores **`schema.min_client_schema`** in `settings`: the oldest client `schema_version` that may still write to it. The last migration of every release sets it, in the same Flyway script: `REPLACE INTO settings VALUES ('schema.min_client_schema', '6');`

At start (and every 5 minutes) every program compares them with the database's current version `db` (from `flyway_schema_history`):

| Situation | Desktop | CLI | Agent |
| --- | --- | --- | --- |
| `db` = own `schema_version` | Normal | Normal | Normal |
| `db` > own, and own ≥ `min_client_schema` (an expand-only change happened) | Normal, plus the update badge | Normal, plus the stderr hint | Normal. Updates in its window. |
| `db` > own, and own < `min_client_schema` (a contract change happened) | **Read-only**, red banner "Update required" with **Update and restart** | Writes refused, exit code 4 with "Run: inv update apply" | Stops printing, sets `update_state = 'update required'`, updates at once (skips rules 3–4 of 5.4) |
| `db` < own `min_schema_version` (updated before the database was migrated) | **Read-only**, banner "Waiting for the database to be upgraded" (admins see **Migrate now**, 6.3) | Writes refused, exit 4, hint `inv db migrate` | Waits and re-checks every 60 s. The migrate agent migrates (6.3). |
| own `min_schema_version` ≤ `db` < own `schema_version` | Normal (the new code tolerates the older schema) | Normal | Normal |

### 6.2 Release rules for migrations (MUST)

- **PATCH**: no migration.
- **MINOR**: expand-only. Add tables, add nullable columns or columns with defaults, add indexes. Never rename, drop or tighten anything. `min_client_schema` stays where it was, so older clients keep writing.
- **MAJOR**: may contract (drop or rename columns, tighten constraints). It must come at least one MINOR release after the expand that prepared it. It raises `min_client_schema`, so older clients go read-only until they update.
- Code reading a column added in this release must also cope with its value being `NULL` in rows written by older clients.
- A migration that rewrites a big table runs in batches of 1,000 rows, so locks stay short and other machines can keep working.
- Golden test: CI applies every migration on a copy of the previous release's seed data, then runs the previous release's DAO test suite against the new schema. Minor releases must pass it.

### 6.3 Who runs the migration

Only a program holding the **migrate account** (main spec 14.4) can migrate. Two ways, pick one in settings (`update.migrate_by`):

**`agent`** (recommended, default once configured): one agent, named in `update.migrate_agent` (e.g. `pi-dymo`), gets `HLINV_DB_MIGRATE_USER` and `HLINV_DB_MIGRATE_PASSWORD` in its environment file.

1. That agent updates its own jar even when a migration is pending (it is the one exception to rule 2 in 5.4). It still respects the window and the delay.
2. The new jar starts, sees `db` < its `schema_version`, and takes the MySQL lock `GET_LOCK('homelabinv_migrate', 0)`. If another program holds it, it waits.
3. **Backup first**: a full dump (main spec 15.4, `inv backup` code) to `update.backup_dir` (default `<agent base>/backups/`), named `pre-migrate-<from>-to-<to>-<timestamp>.sql.zst`. If the backup fails, the migration does not run, and an `update_migration_failed` notification goes out.
4. Run Flyway `migrate()` with the migrate account.
5. Release the lock, raise an `update_migrated` notification ("Database upgraded to schema 7 for 1.5.0"), and carry on as a normal agent.

**`admin`**: an admin's desktop does it. Its config file holds `db.migrate_user` / `db.migrate_password`.

1. The update dialog says "This update changes the database (schema 6 → 7). Other computers keep working, older ones may become read-only until they update." and the button reads **Back up, update and migrate**.
2. After the restart, the new version shows "Upgrade the database now?" with **Back up and migrate**. The same steps 2–5 as above run, with a progress dialog.

In both cases `inv db migrate` stays available by hand, and it also takes a backup first unless `--no-backup` is given.

### 6.4 Rolling back the app after a migration

- **Roll back to 1.4.1** checks the schema first. If 1.4.1's `schema_version` is below `min_client_schema`, the dialog warns: "1.4.1 can only open the database read-only, because the database was upgraded. To fully go back, restore the backup `pre-migrate-6-to-7-…` (shown with its path)."
- The app never runs down-migrations. Going back on the database side means restoring that backup (main spec 15.4), done by hand.

## 7. Security, failure handling, rollback

An updater runs downloaded code on every machine, so it is held to stricter rules than the rest of the app. Every rule here is a MUST.

### 7.1 Checks before anything is installed

1. The manifest signature verifies with a public key compiled into the running app (2.4). HTTPS alone is not enough: a stolen GitHub token or a compromised account could publish a release, but not sign it.
2. `manifest.version` equals the release tag, and is newer than the running version (no downgrade, no replay of an old signed release).
3. Each downloaded file's size and SHA-256 equal its manifest entry, checked before unpacking or running it.
4. Unpacking refuses paths outside the target folder and symlinks pointing outside it (4.3).
5. The new code is smoke-tested before it is switched to (4.4 health check, 5.3 step 3).
6. A failed check deletes the downloaded files, logs the reason, and shows it. It never falls back to an unverified install.

### 7.2 Network rules

- HTTPS only. Any `http://` URL is refused.
- Redirects are followed by our code, not automatically, max 5 hops, and only to these hosts: `api.github.com`, `github.com`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`. Any other host aborts the download.
- The `Authorization` header (private repo token) is sent **only** to `api.github.com`, and is dropped on any redirect to another host. The asset hosts use signed URLs and reject extra auth anyway.
- Proxies: use `ProxySelector.getDefault()` (the JVM picks up `https.proxyHost` etc.). Setting `update.proxy` (e.g. `http://proxy.example.lan:3128`) overrides it.
- Downloads larger than the manifest `size` + 1 KB are cut off.
- Response bodies from the API are capped at 2 MB before JSON parsing.

### 7.3 Failure handling

| Failure | What happens | User sees |
| --- | --- | --- |
| No internet / GitHub down | Check fails, error stored in the cache, next try at the normal interval | Nothing, unless they open **Check for updates** ("Couldn't reach GitHub: …") |
| Rate limited | No call before `X-RateLimit-Reset` (3.2) | "Next check at 14:20" in the check dialog |
| Release without manifest, or bad signature | Release ignored, error logged and stored | "1.4.2 is not a valid signed release" in the check dialog. Admins also get a notification, because it may mean tampering. |
| Download interrupted | `.part` kept, resumed next time (4.3 step 2) | Progress resumes |
| Hash mismatch | File deleted. After 3 tries the version is marked failed until the next check. | "Download corrupted" |
| Not enough disk space | Stop before downloading | "Need 190 MB free in …" |
| Folder swap fails (file locked) | Script retries, then restores `app` and exits (4.4 step 3) | The old version simply starts again next time, with "Update could not be installed" and the log |
| New desktop version doesn't start | Script rolls back after 120 s (4.4 step 7) | "Update to 1.4.2 failed and was undone" |
| New agent doesn't start | Launcher guard rolls back after 3 failed starts (5.4) | `agent_update_failed` notification, Agents tab shows `failed: 1.4.2` |
| Migration backup fails | Migration not run | `update_migration_failed` notification |
| Migration fails mid-way | Flyway stops at the failed script. MySQL DDL is not transactional, so the schema may be half-changed. | `update_migration_failed` with the Flyway error and the backup file to restore. All clients stay read-only (6.1) until it's fixed. |

### 7.4 Manual rollback

- **Desktop**: **Help → About → Roll back to 1.4.1** (only shown while `app.old` exists). It runs the swap script in reverse (`app` ↔ `app.old`), restarts, and marks 1.4.2 as skipped so it isn't offered again. Schema warning as in 6.4.
- **CLI and agent**: `inv update rollback` swaps `current.txt` and `previous.txt`. For an agent, it then restarts the service (`systemctl restart homelabinv-agent` is printed as the hint if it can't signal it).
- Only one step back is possible, because only one previous version is kept. Going further back means installing an older release by hand, with `inv update apply --version 1.3.0 --allow-downgrade` (asks twice, refuses if that version's `schema_version` < `min_client_schema`).

### 7.5 Record keeping

- Every install, rollback and migration writes a `history_events` row with `entity_type = 'system'`, `action = 'update'` and `changes = {"from": "1.4.1", "to": "1.4.2", "program": "desktop", "result": "ok"}`, plus `host`. They show on the Activity screen (main spec 9.3).
- New notification kinds for main spec 13.1: `agent_updated`, `agent_update_failed`, `update_migrated`, `update_migration_failed`, `update_bad_signature`. Desktop installs don't notify anyone else.
- Each base folder keeps `update.log` (last 1 MB) with every step and its timing.

## 8. Settings, code layout, tests

### 8.1 Settings (`settings` table, shared by all machines)

| Key | Default | Meaning |
| --- | --- | --- |
| `update.enabled` | `true` | Master switch for all checks |
| `update.repo` | `"buba0/homelabinv"` | GitHub `owner/repo` |
| `update.channel` | `"stable"` | `stable` or `beta` (3.4) |
| `update.github_token` | `null` | Fine-grained token, only for a private repo (3.2) |
| `update.check_hours` | `6` | Hours between checks |
| `update.proxy` | `null` | HTTPS proxy URL (7.2) |
| `update.desktop_auto_download` | `true` | Download in the background when found (4.1) |
| `update.agent_mode` | `"auto"` | `off`, `notify`, `auto` (5.4) |
| `update.agent_window` | `"03:00-05:00"` | Local time window for unattended agent updates |
| `update.agent_delay_hours` | `24` | Minimum release age before agents auto-update |
| `update.migrate_by` | `"agent"` | `agent` or `admin` (6.3) |
| `update.migrate_agent` | `null` | Name of the agent that migrates |
| `update.backup_dir` | `null` | Where pre-migration backups go (default: the agent's `backups/`) |
| `update.cache` | (written by the app) | Last check result (3.1) |
| `schema.min_client_schema` | (written by migrations) | Oldest client schema that may write (6.1) |

Per-desktop (in `ui-state.json`): channel override, skipped versions, "later" snooze time.

### 8.2 Code layout

Add to the main spec's layout (16.1):

```text
core/src/main/java/dev/homelabinv/core/update/
├─ AppVersion.java          reads version.properties; current(), schemaVersion(), minSchemaVersion()
├─ GitHubReleases.java      API calls, ETag, rate limit, private-repo token (3.2)
├─ SafeHttp.java            HTTPS-only client, manual redirects to allowed hosts, size caps (7.2)
├─ ReleaseManifest.java     record + Jackson parsing, format check
├─ ManifestVerifier.java    Ed25519 signature check with the bundled public key(s)
├─ UpdateChecker.java       shared cache in settings, decision rules (3.3), channels
├─ Downloader.java          resume, SHA-256 while streaming, verify (4.3)
├─ Platform.java            os/arch normalisation
├─ InstallLayout.java       detect managed vs unmanaged desktop installs (4.2), jar layout (5.1)
├─ DesktopInstaller.java    unpack to app.new, zip-slip guard, start swap script (4.3, 4.4)
├─ JarInstaller.java        smoke test, current.txt switch, rollback (5.3, 7.4)
├─ SchemaGate.java          compatibility table (6.1), read-only switch
└─ MigrationRunner.java     GET_LOCK, backup, Flyway migrate (6.3)
core/src/main/resources/update/
├─ update-signing-pub.pem
├─ swap.sh, swap.ps1        desktop swap scripts (4.4)
└─ update-guard.sh, update-guard.cmd   agent rollback guard (5.4)
desktop/.../update/          UpdateBadge, UpdateDialog, PostUpdateNotice, RollbackAction
cli/.../commands/UpdateCommand.java    inv update check|apply|rollback|status
cli/.../agent/AgentUpdater.java        rules 1–5 of 5.4, Update now, exit code 75
buildSrc/ or gradle task     generateUpdateManifest, writeVersionProperties
```

- `core/update` has no Swing imports. The desktop and CLI only call `UpdateChecker`, `DesktopInstaller` and `JarInstaller`.
- Everything that waits or downloads runs off the EDT (main spec 12.5).

### 8.3 Tests

| Kind | What |
| --- | --- |
| Unit | SemVer ordering incl. pre-releases; os/arch normalisation; offer rules (3.3) table-driven; agent rules (5.4) with a fake clock; schema gate table (6.1) every row |
| Signature | Valid manifest accepted. One byte changed in the manifest → refused. Signature from another key → refused. Manifest version ≠ tag → refused. |
| Download | Local HTTPS test server (WireMock with a self-signed cert trusted in the test): resume after a cut connection, hash mismatch, oversize body, redirect to a non-allowed host refused, `Authorization` not forwarded on redirect, 304 handling, rate-limit headers |
| Unpack | Zip-slip entry refused; symlink escape refused; executable bits kept from tar.gz |
| Swap script | Run `swap.sh` (Linux/macOS CI) and `swap.ps1` (Windows CI) against a fake app folder whose "app" is a tiny script: success path, new app exits before `ok` → rolled back, old pid never exits → nothing changed |
| Jar update | Smoke test failure keeps the old jar; `current.txt` switch is atomic (killed mid-write leaves the old value); launcher guard rolls back after 3 failed starts |
| Migration | Testcontainers MySQL: migrate agent takes the lock, a second one waits; backup failure blocks the migration; old client becomes read-only after a contract migration |
| End to end (manual, before each release) | Install 1.4.1 on Linux, Windows and macOS, publish 1.4.2 to a test repo (`update.repo` pointed at it), update all three plus one agent, then roll each back |

### 8.4 Acceptance checks (phase 11)

- [ ] A tag push produces a GitHub Release with all assets, a manifest and a valid signature, with no manual steps.
- [ ] A desktop on 1.4.1 shows **Update 1.4.2** within one check, updates with one click and restarts into 1.4.2 on Linux, Windows and macOS.
- [ ] A deliberately broken 1.4.2 (exits at start) is rolled back automatically on all three, with the failure shown.
- [ ] An agent on the DYMO machine updates itself inside its window, keeps printing afterwards, and a broken jar rolls back after 3 starts.
- [ ] A release with a schema change: the migrate agent backs up and migrates once, older clients behave per 6.1, and nobody else needs the migrate account.
- [ ] A manifest signed with the wrong key is refused everywhere and raises `update_bad_signature`.
- [ ] Ten machines behind one IP never hit the GitHub rate limit in a week (check `update.log`).

## 9. Notes from building it (phase 11)

**Settled 2026-12-06:**

- **macOS assets are optional in a release.** GitHub's macOS runners (arm64 especially) are often slow to start or never start, so the publish job (2.5) does not wait for them. The Linux, Windows and CLI assets are built, hashed into the manifest, signed and published; a macOS job that does finish uploads its zip and dmg to the release afterwards. Those late assets are **not in the signed manifest**, so a Mac does not self-update from that release (3.3 rule 3 finds no asset and it gets the manual route). Rule 2.5.4 ("if any step fails, nothing is published") applies to every job except the macOS ones.
- **The repository is private**, so every machine needs `update.github_token` (a fine-grained PAT, Contents: Read-only on `buba0/homelabinv`) before checks work (3.2).
- **Pre-migration backups are `.sql.gz`**, not `.sql.zst` (6.3): the JDK has no zstd, and `inv backup` already writes gzip. Restore with `gunzip -c file.sql.gz | mysql homelabinv`.
- **Release tests run on the Linux x64 job only.** Testcontainers needs Linux Docker, which the Windows, macOS and Linux arm64 runners don't offer; those jobs only package. The same tests also run on every push (`build.yml`).
- **The agent guard scripts live in `packaging/cli/`** (`inv`, `inv.cmd`, `update-guard.sh`, `update-guard.cmd`, `install.sh`) and ship in `homelabinv-cli-<version>.zip`, because only installs use them; the swap scripts are app resources (`core/src/main/resources/update/`) as 8.2 says.
- **V3 migration** (`V3__self_update.sql`) adds `agents.update_requested` / `update_state`, widens `agents.version` to 40 characters (dev versions are `0.0.0-dev+<12-char commit>`), and sets `schema.min_client_schema = 2`. It is expand-only, so schema-2 programs keep writing. Builds from this phase on have `schema_version = min_schema_version = 3`: they wait (read-only) on a schema-2 database until it is migrated.
- **Version source**: `-PappVersion=` (CI passes the tag), then `GITHUB_REF_NAME` on a tag build, then `git describe --tags --exact-match`, else `0.0.0-dev+<commit>`. `inv --version` prints exactly the version. jpackage gets the numeric part (`0.0.0` for dev builds).
- **macOS**: jpackage refuses an app version whose first number is 0, so the optional macOS jobs only work from `v1.0.0` on. Linux and Windows don't mind.
- **Restart now** refuses while `pending-scans.json` holds scans. The app has no unsaved-form prompt at exit, so there is nothing else to ask.
- The swap script's waits can be shortened for tests (`HLINV_SWAP_WAITS`, `HLINV_SWAP_TIMEOUT`, `HLINV_SWAP_LAUNCHER`).

**Built and verified in phase 11 (2026-12-06):**

- Signature (valid, one byte changed, other key, version ≠ tag, key rotation, the bundled key), manifest format checks, SemVer order with pre-releases, os/arch normalisation (`UpdateCoreTest`, `UpdateRulesTest`).
- `SafeHttp` against a local HTTPS server with a self-signed certificate: HTTPS only, redirects only to allowed hosts, token not forwarded to another host, redirect loop, body caps; `GitHubReleases` 304 and rate-limit headers; downloader resume after a cut connection, hash mismatch, oversize body (`UpdateCoreTest`).
- Shared cache: two machines, one GitHub call; forced check sends the ETag; a tampered `update.cache` row is refused on read; bad signature → `update_bad_signature`; offer rules (newer, too old, no asset, dev build) (`UpdateFlowIT`).
- Jar update: smoke-test failure keeps the old jar, atomic `current.txt` switch, only two jars kept, rollback; agent rules 1–5 with a fixed clock, **Update now** outside the window → exit 75 → the new version reports `ok`, `agent_updated`; a guard rollback is reported as `failed:<version>` + `agent_update_failed`; the launcher guard rolls back after three failed starts, run as the real `inv` + `update-guard.sh` (`UpdateFlowIT`, `UpdateRulesTest`, `LauncherGuardTest`).
- Migration runner: busy when another program holds `homelabinv_migrate`, a failed backup blocks the migration, a successful run writes `pre-migrate-<from>-to-<to>-*.sql.gz` and `update_migrated` (`UpdateFlowIT`). Schema gate: every row of 6.1 (`UpdateRulesTest`).
- Desktop: layout detection, tar.gz unpack keeps modes, zip-slip and symlink escapes refused, version check of the unpacked app; `swap.sh` success, new version exits before `ok` → rolled back and the old one started with `--update-failed`, old process never exits → nothing changed, verify-only and user rollback (`DesktopInstallerTest`).
- **Linux end to end with real builds**: app-images built as 1.0.0 and 1.0.1, 1.0.0 installed with `install.sh` into a fresh home, running; 1.0.1 unpacked by `DesktopInstaller`, `swap.sh` waited for 1.0.0 to exit, swapped, started 1.0.1, which reported `ok` 2 s later and showed "Updated to 1.0.1".
- An `openssl pkeyutl -sign -rawin` signature (what `release.yml` does) verifies against the bundled key; a changed manifest doesn't.

**Not verified here (needs a published release, other OSes or hardware):** the acceptance checks of 8.4 that need a tag push (a real GitHub Release with every asset, the check against api.github.com with the private-repo token), `swap.ps1` and `update-guard.cmd` on Windows, the macOS zip/`open -n` path, the MSI and dmg manual routes, an agent updating inside its window on the DYMO Pi under systemd, and ten machines' rate-limit use over a week.
