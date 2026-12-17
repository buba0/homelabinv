# Configuration

HomelabInv keeps the settings of one computer in **`config.toml`** and the settings shared by
everyone in the database (Settings window). This page is about `config.toml`.

You normally never edit it by hand: the **setup wizard** writes it on first start, and
**Settings → This computer → Run setup again…** (or `inv setup`) changes it later.

## Where it is

| OS | File |
| --- | --- |
| Linux | `$XDG_CONFIG_HOME/homelabinv/config.toml` (default `~/.config/homelabinv/config.toml`) |
| macOS | `~/Library/Application Support/HomelabInv/config.toml` |
| Windows | `%APPDATA%\HomelabInv\config.toml` |

`--config <file>` (desktop and `inv`) uses another file. The file is created with mode `600` on
Linux and macOS.

## Order

Later wins:

1. built-in defaults (no host, no user, no password)
2. `config.toml`
3. environment variables: `HOMELABINV_<KEY>` with dots as underscores, e.g. `db.host` →
   `HOMELABINV_DB_HOST`, `db.password` → `HOMELABINV_DB_PASSWORD`. The older `HLINV_` prefix is
   still accepted.
4. command-line options (`--config`, the options of `inv setup`)

## Keys

```toml
[db]
host = "db.example.lan"      # no default
port = 3306
name = "homelabinv"
user = "homelabinv_app"      # no default
tls = "verify"               # disabled | preferred (default) | required | verify
# tls_ca = "/etc/homelabinv/mysql-ca.pem"   # CA for verify, if not in the system store
# migrate_user = "homelabinv_migrate"       # account for creating/upgrading the schema

[auth]
mode = "builtin"             # builtin (default) | external-table
# with mode = "external-table" (read only; HomelabInv never writes to it):
# db = "accounts_db"
# table = "users"
# col_username = "username"  # default username
# col_hash = "password_hash" # default password_hash; bcrypt $2a/$2b/$2y, Argon2, PBKDF2, scrypt
# col_id = "id"              # default id; a unique number per person
# col_active = "enabled"     # optional; 0 blocks the login

[ui]
language = "system"          # system | en | pl (after a restart)
# theme, font_size, scale, last_user: written by the app

[update]
enabled = true
# repo = "your-name/homelabinv"           # default: the official releases
# public_key = "/path/to/update-signing-pub.pem"   # or the PEM text; default: the bundled key

[secrets]
store = "auto"               # auto | keychain | file
```

`session.token` (Remember me / `inv login`) and `agent.name` are written by the app.

## Passwords

`db.password` and `db.migrate_password` are not in `config.toml`. They are stored in the OS
keychain:

| OS | Store | Tool used |
| --- | --- | --- |
| macOS | login keychain, service `HomelabInv` | `security` |
| Linux | Secret Service (GNOME Keyring, KWallet) | `secret-tool` (package `libsecret-tools`) |
| Windows | Credential Manager, target `HomelabInv:…` | PowerShell (`CredWrite`/`CredRead`) |

The password is passed to these tools on standard input, never as a command-line argument.

**Fallback:** with `store = "auto"`, when the tool is missing or the keychain can't be used (no
desktop session, locked keyring), the passwords go to **`secrets.properties` next to
`config.toml`**, mode `600`, not encrypted. The wizard's summary says which store is used, and the
log warns. `store = "file"` always uses that file (headless agents); `store = "keychain"` fails
instead of falling back.

For services and scripts, `HOMELABINV_DB_PASSWORD` (environment) is read first, then a
`password` key in `[db]` (logged as a warning), then the keychain.

## Logins

* **Built-in users** (`auth.mode = "builtin"`, the default): users and bcrypt password hashes live
  in the HomelabInv database (`local_users`). The setup wizard creates the first admin; admins add
  people in **Settings → Users and roles** or with `inv users add <name> <role>`; everyone can
  change their own password (`inv users passwd`).
* **An existing users table** (`auth.mode = "external-table"`): HomelabInv only reads it. The
  database account needs `SELECT` on those columns only, e.g.
  `GRANT SELECT (id, username, password_hash) ON accounts_db.users TO 'homelabinv_app'@'%';`.
  Roles still live in HomelabInv (`app_users`).

## `inv setup`

The wizard's steps without a window. At a terminal it asks for what is missing; for scripts:

```sh
HOMELABINV_DB_PASSWORD=… HOMELABINV_DB_MIGRATE_PASSWORD=… HOMELABINV_ADMIN_PASSWORD=… \
inv setup -y --db-host db.example.lan --db-user homelabinv_app --db-tls verify \
  --migrate-user homelabinv_migrate --create-schema --admin-user alice --prefix INV
```

`--password-stdin` reads the passwords from standard input instead, one per line in that order
(only those that are needed). See `inv setup --help` for the external-table options.
