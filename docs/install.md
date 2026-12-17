# Installing HomelabInv

HomelabInv has three programs that share one MySQL database:

- the **desktop app** (Linux, Windows, macOS),
- the **`inv` CLI** (any OS with Java 21),
- the **print agent**, which prints queued label jobs and runs the scheduled checks.

Release files are on the [Releases page](https://github.com/buba0/homelabinv/releases). Check
them first (see [Verifying a download](#verifying-a-download)).

## Desktop app

The usual install is per user (no admin rights) and **updates itself** (see
[updating.md](updating.md)). Each archive bundles its own Java runtime.

| OS | File | Install |
| --- | --- | --- |
| Linux | `homelabinv-desktop-<version>-linux-x64.tar.gz` | Unpack, run `./install.sh`. Goes to `~/.local/share/homelabinv/`, with a menu entry and `~/.local/bin/homelabinv`. |
| Windows | `homelabinv-desktop-<version>-windows-x64.zip` | Unpack, run `powershell -ExecutionPolicy Bypass -File install.ps1`. Goes to `%LOCALAPPDATA%\HomelabInv\` with a Start menu shortcut. |
| macOS (Apple Silicon or Intel) | `homelabinv-desktop-<version>-macos-<arch>.zip`, when attached | Unpack, run `./install-macos.sh`. Goes to `~/Applications/HomelabInv/`. If a release has no macOS files, [build the app yourself](#build-the-macos-app-yourself). |

GitHub's hosted macOS build machines don't start reliably, so releases are built on Linux and
Windows only. macOS files, when a release has them, were built on a Mac and uploaded by hand;
they are not in the update manifest, so a macOS install doesn't update itself: install the next
release the same way.

Alternatives that are updated by hand or by the package manager: `homelabinv_<version>_amd64.deb`
(installs to `/opt/homelabinv`), `homelabinv-<version>.msi`.

### Unsigned builds (macOS and Windows)

The release builds are **not code-signed** yet (no Apple Developer ID, no Windows code-signing
certificate). The operating system warns the first time you open them. Check the download
against `SHA256SUMS.txt` and its build provenance first, then:

- **macOS (Gatekeeper)**: open the app once; when macOS says it can't check it for malicious
  software, open **System Settings → Privacy & Security**, scroll to the message about
  HomelabInv and click **Open Anyway**, then confirm. Alternatively, before installing, remove
  the quarantine flag from the unpacked folder: `xattr -dr com.apple.quarantine <folder>`.
- **Windows (SmartScreen)**: when "Windows protected your PC" appears, click **More info**, then
  **Run anyway**. PowerShell may also need `-ExecutionPolicy Bypass` for `install.ps1`, as shown
  above.

The self-updater checks every update with an Ed25519 signature (see [updating.md](updating.md)),
so the one-time step above is only needed for the first install.

### First start

On first start (no `config.toml` yet) a setup wizard runs once:

1. **Language**: System, English or Polski.
2. **Database**: host, port, database, user, password, TLS, and optionally a *schema account*
   that may create tables · **Test connection**. An empty database gets **Create schema**; an
   older one **Upgrade schema**; an existing HomelabInv database is used as it is.
3. **Logins**: *Built-in users* (create the first admin) or *an existing users table* (database,
   table, username and hash columns · **Test login**; read only).
4. **Labels**: the tag prefix (default `INV`; an existing database keeps its own).
5. **Updates**: on or off; the release repository and signing key default to the official ones.
6. **Summary · Finish**: writes `config.toml`; the passwords go to the OS keychain (or, without
   one, to a mode-600 `secrets.properties` next to it).

Everything can be changed later: Settings → This computer → **Run setup again…** (a new
database connection is used after a restart). Without a desktop, `inv setup` asks the same
questions, or takes options and environment variables for scripts. Details:
[configuration.md](configuration.md). Coming from an older version:
[install/existing-install.md](install/existing-install.md).

## CLI

Needs Java 21. Unpack `homelabinv-cli-<version>.zip` and run `./install.sh`. It creates the
self-updating layout in `~/.local/share/homelabinv-cli/` (`inv`, `current.txt`, `lib/`) and links
`~/.local/bin/inv`. Or run the jar directly: `java -jar homelabinv-cli-<version>.jar`.

```bash
inv login alice
inv ls 'status:deployed loc:LAB-RACK-A'
inv add --cat "Hard drive (HDD)" --name "WD Red 8TB" --serial SN-TEST-0001 --loc OFFICE-SHELF-2 --print
inv mv INV-000123 LAB-RACK-A
inv print loc LAB-RACK-A
inv report power --csv power.csv
inv export csv 'loc:LAB' > lab.csv
inv import csv lab.csv --dry-run
inv backup --out /var/backups/homelabinv
inv update check          # exit 8 when an update is available
inv update apply          # download, verify, smoke-test, switch; inv update rollback goes back
```

`inv --help` and `inv <command> --help` list everything; `--json` gives machine-readable output.
Exit codes: 0 ok, 2 validation, 3 not found, 4 database unreachable or wrong schema, 5 conflict,
6 printer, 8 update available, 75 agent restarting after an update.

## Print agent

The agent prints queued label jobs and, on exactly one machine at a time, runs the scheduled
checks (alerts, notifications, webhooks, purges, update checks). Service files are in
`packaging/agent/` (also inside the CLI zip as `agent/`):

- **Linux** (e.g. a Raspberry Pi next to the DYMO): `sudo ./install.sh --system` puts the jar
  layout in `/opt/homelabinv`, owned by a `homelabinv` user; then install
  `homelabinv-agent.service`, `agent.env.example` and the udev rule `99-dymo.rules`. The steps are
  at the top of the unit file.
- **Windows**: `winsw/homelabinv-agent.xml` for [WinSW](https://github.com/winsw/winsw).
- **macOS**: `dev.homelabinv.agent.plist` for `~/Library/LaunchAgents/`.

`inv agent doctor` checks the printer, USB permissions and the database.

## Database

MySQL 8.0.36+ or 8.4 LTS, InnoDB, `utf8mb4`.

### One command (Linux server)

On the Linux machine that will hold the data (Ubuntu 22.04+, Debian 12+, Fedora, RHEL/Rocky/Alma
9+), from a clone of this repository:

```bash
sudo bash install/server-install.sh
```

It installs MySQL 8 and Java 21, creates the database, an app account, a migrate account and a
backup account with generated passwords, builds the `inv` CLI into `/opt/homelabinv`, runs the
migrations and asks for the first admin login. It also sets up a nightly dump into
`/var/backups/homelabinv` and opens port 3306 for your local network. Options are listed at the
top of the script (e.g. `HLINV_SUBNET='192.168.1.%'` for the hosts allowed to connect).

### By hand

1. Create a database and two accounts, with your own strong passwords:

   ```sql
   CREATE DATABASE homelabinv CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
   -- day-to-day account: data only
   CREATE USER 'homelabinv'@'192.168.1.%' IDENTIFIED BY 'change-me';
   GRANT SELECT, INSERT, UPDATE, DELETE ON homelabinv.* TO 'homelabinv'@'192.168.1.%';
   -- schema changes (setup and upgrades) only
   CREATE USER 'homelabinv_migrate'@'192.168.1.%' IDENTIFIED BY 'change-me-too';
   GRANT ALL PRIVILEGES ON homelabinv.* TO 'homelabinv_migrate'@'192.168.1.%';
   ```

2. Run the migrations with the migrate account: `inv db status`, then `inv db migrate`.
3. Use TLS to the database where you can (`sslMode=VERIFY_IDENTITY` with a proper server
   certificate).

The design notes for the server settings are in [design/SPEC.md](design/SPEC.md) section 15.

### Backups

Everything, attachments included, is in the one database, so one dump is a full backup.
`inv backup --out <dir>` uses `mysqldump` when it is installed, otherwise it writes the dump
itself. Restore either kind with `mysql homelabinv < homelabinv-<date>.sql`.

## Building from source

Needs a JDK 21 and, for the tests, Docker.

```bash
./gradlew build                     # compile, Spotless, unit + Testcontainers tests
./gradlew :cli:shadowJar :desktop:shadowJar
./gradlew :desktop:desktopArchive   # self-updating app-image archive for this OS (tar.gz / zip)
./gradlew :desktop:jpackage         # native installer for this OS (-PinstallerType=deb|rpm|msi|dmg)
```

`install/install.sh` (Linux, macOS) and `install/install.ps1` (Windows) clone the repository,
build the app for this computer and run the per-user installer. `HOMELABINV_REF=<branch or tag>`
builds something other than `main`.

A build from source has the version `0.0.0-dev+<commit>` and never updates itself.

## Verifying a download

Every release has a `SHA256SUMS.txt` and a build provenance attestation made by GitHub Actions:

```bash
F=homelabinv-desktop-<version>-linux-x64.tar.gz
grep " $F\$" SHA256SUMS.txt | shasum -a 256 -c -
gh attestation verify "$F" --repo buba0/homelabinv
```

macOS files are built on a Mac and uploaded by hand: they have a `<file>.sha256` next to them
but no GitHub attestation.

## Build the macOS app yourself

On a Mac (Apple Silicon or Intel; the app is built for the Mac you build it on):

1. Install a JDK 21 that includes `jpackage`, e.g. [Temurin 21](https://adoptium.net/temurin/releases/?version=21)
   or `brew install --cask temurin@21`, plus the Xcode command line tools (`xcode-select --install`).
   Check with `java -version` and `jpackage --version`.
2. Get the source of the release you want:

   ```bash
   git clone --branch v<version> https://github.com/buba0/homelabinv.git
   cd homelabinv
   ```

3. Build the app (tests are skipped here; CI already ran them for the tag):

   ```bash
   ./gradlew :desktop:desktopArchive -PappVersion=v<version>
   ./gradlew :desktop:jpackage -PinstallerType=dmg -PappVersion=v<version>   # optional .dmg
   ```

   Results:
   - `desktop/build/dist/homelabinv-desktop-<version>-macos-<arch>.zip`: `HomelabInv.app` plus
     `install-macos.sh`.
   - `desktop/build/jpackage/out/HomelabInv-<version>.dmg` (if you ran the second command).
4. Install it: unpack the zip and run `./install-macos.sh` (puts `HomelabInv.app` in
   `~/Applications/HomelabInv/`), or open the `.dmg` and drag the app to Applications. The build is
   unsigned: the first start needs the "Open anyway" step from
   [Unsigned builds](#unsigned-builds-macos-and-windows), or
   `xattr -dr com.apple.quarantine ~/Applications/HomelabInv`.

### Shipping a macOS build with a release (maintainers)

After the release workflow has made the draft (or for a published release):

```bash
cd desktop/build/dist && shasum -a 256 homelabinv-desktop-<version>-macos-*.zip > "$(ls homelabinv-desktop-<version>-macos-*.zip).sha256"
gh release upload v<version> homelabinv-desktop-<version>-macos-*.zip* --repo buba0/homelabinv
# optional dmg
cd ../jpackage/out && shasum -a 256 HomelabInv-<version>.dmg > HomelabInv-<version>.dmg.sha256
gh release upload v<version> HomelabInv-<version>.dmg* --repo buba0/homelabinv
```

Upload them only after signing the update manifest is done or before publishing; they don't go
into `update-manifest.json`, so the signature is unaffected.
