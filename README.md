# HomelabInv

An inventory for homelabs and small server rooms: a Java 21 desktop app (Swing), the `inv`
command-line tool and a print agent for label printers. Every program talks straight to one
MySQL database. There is no web server to run and no API to expose.

> Screenshots: coming soon (made from demo data).

## Features

- **Items** with categories, custom fields, tags, parent/child (server → disks), statuses with
  rules, loans, RMA, sold/disposed, full history and soft delete with undo.
- **Locations** as a tree (site → room → rack → shelf) and **rack elevations** with drag and drop.
- **Labels** on DYMO LabelManager (USB HID), Zebra (ZPL over TCP) and PDF label sheets;
  pre-printed labels you fill by scanning (pending labels), label reassignment and print jobs
  through agents.
- **Scanning** with a USB barcode/QR scanner anywhere in the main window: view, move, status,
  check-out, add-to-parent, stock, audit, fill and reassign modes.
- **Filters and saved views** on every list, shareable, pinned to the sidebar, with alerts when a
  view changes.
- Purchases, warranty, maintenance plans, consumable stock with a shopping list.
- Notifications in the app, ntfy, e-mail and Discord; outgoing signed webhooks.
- Markdown notes with mentions, attachments (photos stripped of EXIF), network interfaces and
  cabling.
- Dashboard, reports (value, power, disks, insurance) as CSV/PDF, CSV import/export, SMART
  import, backups.
- Signed self-update for the desktop app, the CLI and print agents, from GitHub Releases.

### Supported printers

| Printer | Connection |
| --- | --- |
| DYMO LabelManager (e.g. 280, PnP) | USB HID, or the Windows USB printer driver |
| Zebra (ZPL) | TCP, port 9100 |
| Any printer | PDF label sheets |

Nothing assumes a printer exists: add yours in Settings → Printers.

## Requirements

- Java 21 for the CLI and the agent (the desktop downloads bundle their own runtime).
- MySQL 8.0.36+ or 8.4 LTS.
- Linux, Windows or macOS.

## Quick start

1. **Database.** On a Linux machine that will hold the data, run the
   [server installer](install/server-install.sh) (`sudo bash install/server-install.sh`), or
   create a MySQL database and accounts by hand ([docs/install.md](docs/install.md#database)).
2. **Desktop app.** Download the archive for your OS from the
   [latest release](https://github.com/buba0/homelabinv/releases/latest), unpack it and run the
   included installer (`./install.sh`, `install.ps1` or `./install-macos.sh`). The builds are not
   code-signed yet; see [docs/install.md](docs/install.md) for the one-time "open anyway" step.
   On macOS, if the release has no macOS file, [build the app on your Mac](docs/install.md#build-the-macos-app-yourself)
   (a JDK 21 and two Gradle commands).
3. **First start.** A setup wizard asks for the language, the database connection (and creates
   the schema in an empty database), who can log in (built-in users with a first admin, or an
   existing users table), the label prefix and updates. Passwords go to the OS keychain. Log in
   and start adding items. On a machine without a desktop, `inv setup` does the same; see
   [docs/configuration.md](docs/configuration.md).
4. **CLI (optional).** Unpack `homelabinv-cli-<version>.zip`, run `./install.sh`, then:

   ```bash
   inv login alice
   inv ls 'status:deployed loc:LAB-RACK-A'
   inv add --cat "Hard drive (HDD)" --name "WD Red 8TB" --serial SN-TEST-0001 --loc OFFICE-SHELF-2 --print
   inv mv INV-000123 LAB-RACK-A
   inv --help
   ```

## Documentation

- [Install](docs/install.md): desktop app, CLI, print agent, database, building from source.
- [Configuration](docs/configuration.md): `config.toml`, passwords in the keychain, `inv setup`.
- [Moving an existing install](docs/install/existing-install.md) to this version.
- [Updating](docs/updating.md): self-update, how releases are signed, signing keys for forks.
- [Design docs](docs/design/): the specifications the app is built from.
- [Changelog](CHANGELOG.md)

## Building from source

```bash
./gradlew build                     # compile (-Xlint:all -Werror), Spotless, unit + Testcontainers tests
./gradlew :cli:shadowJar :desktop:shadowJar
./gradlew :desktop:desktopArchive   # self-updating app-image archive for this OS
```

Database tests need Docker (Testcontainers starts `mysql:8.4`); the GUI tests need a display
(Xvfb on a server). Details are in [CONTRIBUTING.md](CONTRIBUTING.md).

## Contributing and security

Contributions are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). Please report security
problems privately as described in [SECURITY.md](SECURITY.md).

## License

Apache License 2.0: see [LICENSE](LICENSE) and [NOTICE](NOTICE).
Copyright 2026 [buba0](https://github.com/buba0).
