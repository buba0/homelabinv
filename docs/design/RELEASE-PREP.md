# HomelabInv – Public Release Prep


## 1. Purpose, order of work, ground rules

This doc tells Claude Code how to turn the private HomelabInv repo into a clean public GitHub release: no secrets, nothing tailored to one person's homelab, scanned for vulnerabilities. File name in the repo: `RELEASE-PREP.md`.

### 1.1 Order of work (MUST)

| Step | What | Done when |
| --- | --- | --- |
| 0 | Finish `PENDING-LABELS.md` (F-21) and every open FIXES item planned for this release | Its acceptance checks (10.4) pass, all tests green |
| 1 | Create branch `release/1.0.0` from the main branch | – |
| 2 | Repo cleanup (section 2) | Clean tree, standard files present |
| 3 | Secrets: find and remove from the **working tree** (section 3.1–3.4) | Scanners find nothing in the tree |
| 4 | Generalize code and docs (section 4) | Grep for the personal-term list (4.1) finds nothing outside allowed places |
| 5 | Vulnerability scan and fixes (section 5) | No open Critical/High |
| 6 | Release build in CI (section 6) | Draft release with artifacts |
| 7 | Write `RELEASE-REPORT.md` (section 7) and **stop** | The user reviews |
| 8 | Copy the cleaned tree into a new repo as one commit (3.5), after the user's OK | User creates the new repo and pushes |

Steps 2–5 may repeat: a fix in step 5 is followed by re-running the secret scan and the term grep.

### 1.2 Ground rules for Claude Code

- **Never** force-push, delete remote branches or tags, publish a release, change repo visibility, or change GitHub settings. Prepare everything, then tell the user what to run.
- **Never** print a secret's value in chat, logs, commits, or the report. Refer to it as `file:line` + type + first 4 characters, e.g. `config/app.properties:12 MySQL password ("abcd…")`.
- **Never** send code or secrets to an outside service without asking. Scanners run locally. TruffleHog runs with `--no-verification` (verification would send found secrets to their provider).
- **Never** rotate credentials yourself (changing the MySQL password, GitHub tokens, signing keys). List them for the user (3.6).
- **Never** touch the live database at the old private address. Tests use Testcontainers only.
- Small commits, one topic each, with conventional messages (`chore: …`, `fix(security): …`, `docs: …`).
- If unsure whether something is personal or a secret, treat it as one and list it in the report under "Please check".
- Behaviour of the app must not change for the existing install, except where config moves to a file (4.2): the existing setup keeps working through a migration of its settings (4.3).

## 2. Repo cleanup

### 2.1 Remove from the tree

List first (`git ls-files` + `git status --ignored`), put the list in the report, then remove:

| What | Examples |
| --- | --- |
| Build output | `build/`, `out/`, `*.jar` (except `gradle/wrapper/gradle-wrapper.jar`), `*.dmg`, `*.msi`, `app-image/` |
| IDE and OS files | `.idea/`, `*.iml`, `.vscode/` (keep a shared `extensions.json` only if useful), `.DS_Store`, `Thumbs.db` |
| Logs and dumps | `*.log`, `launcher.log`, `*.sql` dumps (not Flyway migrations), `*.hprof` |
| Local config | `.env`, `*.local.*`, `config.toml`, `application-*.properties` with real values (3.3) |
| Personal files | screenshots or photos showing real inventory, notes, scratch scripts, exported CSVs |
| Keys | any `*.pem`, `*.key`, `*.p12`, Ed25519 private key files (3.x: these also need rotation) |
| Dead code | commented-out blocks, debug `System.out`, TODOs that mention people or private hosts (rewrite neutral or delete) |

### 2.2 Files to add or fix

| File | Content |
| --- | --- |
| `.gitignore` | Gradle, IDE, OS, logs, `.env*`, `config.toml`, `*.key`, `*.pem`, `secrets/`, `local/` |
| `.gitattributes` | `* text=auto`, `*.sh text eol=lf`, `*.ps1 text eol=crlf`, `*.bat eol=crlf`, binaries (`*.png`, `*.icns`, `*.ico`, `*.ttf`) `binary` |
| `README.md` | What it is, screenshot (made from demo data, 4.4), features, supported printers, requirements (Java 21, MySQL 8), quick start, links to docs |
| `LICENSE` | **A**pache-2.0 (7.3). Plus a NOTICE file: "HomelabInv – Copyright 2026 buba0 (https://github.com/buba0)". Every source file gets a short SPDX header: // SPDX-License-Identifier: Apache-2.0 |
| `SECURITY.md` | How to report a vulnerability privately (GitHub private advisories), supported versions |
| `CONTRIBUTING.md` | Build, test, code style, commit messages, how to run against a test DB |
| `CHANGELOG.md` | Keep a Changelog format, `1.0.0` entry listing features |
| `config.example.toml` | Every setting with a safe example value and a comment (4.2) |
| `.github/ISSUE_TEMPLATE/` | bug report (OS, Java version, printer, log excerpt), feature request |
| `.github/pull_request_template.md` | checklist: tests, docs, no secrets |
| `.github/dependabot.yml` | gradle + github-actions, weekly |
| `.github/workflows/` | `ci.yml`, `security.yml`, `release.yml` (sections 5, 6) |

### 2.3 Docs layout

```
docs/
  install.md            # per OS, incl. launcher scripts
  configuration.md      # every setting, from config.example.toml
  database.md           # creating the DB + user, grants, auth options (4.2)
  printers.md           # DYMO, Zebra, PDF, agent setup
  updating.md           # self-update, signing keys for forks
  user-guide/           # screens, scan modes, pending labels, shortcuts
  design/               # the spec docs, generalized (4.4)
    SPEC.md  SELF-UPDATE.md  MENUS.md  FIXES.md  LINKING.md
    LABEL-REASSIGN.md  PENDING-LABELS.md  RELEASE-PREP.md
```

Spec docs are written for building the app, not for users: `docs/design/README.md` says so in one line and points users to `user-guide/`.

### 2.4 Code tidiness

- Add Spotless (google-java-format or palantir, whichever is closest to the current style) and run it once in its **own commit**, so later diffs stay readable.
- Version `1.0.0` in one place (`gradle.properties`), read by the app's About box, the update check and jpackage.
- Launcher scripts (`run-homelabinv.sh`, the PowerShell one) move to `scripts/` with no personal paths (4.1).

## 3. Secrets

A secret that was ever committed is in the git history, even if a later commit removed it. Removing it from the tree isn't enough: it must be **rotated** (3.6), and the history rewritten (3.5) before the repo goes public.

### 3.1 What counts as a secret here

| Secret | Likely places |
| --- | --- |
| MySQL user + password for the app DB and the `auth` DB | `*.properties`, `config.*`, launcher scripts, tests, README examples |
| bcrypt hashes of real users (`$2y$10$…`) | test fixtures, SQL seeds, docs, issue text pasted into files |
| Ed25519 **private** signing key for updates | key files, `gradle.properties`, CI files, scripts |
| GitHub tokens (`ghp_`, `github_pat_`, `gho_`) | release scripts, update code, CI |
| Any other API key / SMTP password (e-mail digest, 9.2) | config, tests |
| Agent shared secrets / tokens, if the agent authenticates | config |

Not secrets, but private (handled in section 4): the private IP, usernames, hostnames, location names.

### 3.2 Scan (local only)

Install into a tool folder outside the repo. Run on the **whole history**, every branch and tag:

```bash
git fetch --all --tags
gitleaks git --log-opts="--all" --redact --report-format json --report-path ../scan/gitleaks.json .
trufflehog git file://$PWD --no-verification --json > ../scan/trufflehog.json
```

Plus project-specific greps over the tree **and** history (`git log -p --all`), because generic scanners miss these:

```bash
PATTERNS='\$2[aby]\$[0-9]{2}\$|password\s*[=:]|passwd|jdbc:mysql://|<private-subnet>|BEGIN [A-Z ]*PRIVATE KEY|ghp_|github_pat_|ed25519|signing[._-]?key|secret|token'
git grep -nIiE "$PATTERNS" $(git rev-list --all) -- . ':!*.lock' > ../scan/grep-history.txt
git grep -nIiE "$PATTERNS" > ../scan/grep-tree.txt
```

- Scan output stays in `../scan/` (outside the repo) and is never committed. The report (7.1) lists findings redacted, as in 1.2.
- Every hit is classed: **real secret** / **private, not secret** (section 4) / **false positive** (add to `.gitleaks.toml` allowlist with a comment why).

### 3.3 Move config out of the code

- No credential in source, resources, or tests. The app reads (in this order, later wins):
  1. built-in defaults (no host, no password)
  2. `config.toml` in the OS config dir (`~/Library/Application Support/HomelabInv/`, `%APPDATA%\HomelabInv\`, `$XDG_CONFIG_HOME/homelabinv/`)
  3. environment variables `HOMELABINV_DB_URL`, `HOMELABINV_DB_USER`, `HOMELABINV_DB_PASSWORD`, …
  4. CLI flags (`--config`, `--db-url`)
- The DB password is stored in the OS keychain when the desktop app saves it (macOS Keychain, Windows Credential Manager, libsecret on Linux), and only falls back to the config file with permissions `600` and a warning.
- First start with no config: a **setup wizard** (4.2) instead of a crash.
- `config.example.toml` has placeholders only (`password = "change-me"`).
- Tests use Testcontainers with generated passwords. Test fixtures with users use hashes of the password `test`, made in the test.

### 3.4 Prevent it happening again

- `.gitleaks.toml` with the project patterns from 3.2.
- A pre-commit hook (`scripts/install-hooks.sh`) running `gitleaks protect --staged`.
- CI job (5.3) running gitleaks on every push and PR; fails the build on a finding.
- GitHub secret scanning + push protection: listed in the report for the user to switch on (Claude Code doesn't change settings).

### 3.5 History rewrite (only with the user's yes)

**Decision: new repo, one squashed commit** (less work, 7.3). Skip steps 2–5 below. Instead: Claude Code prepares the cleaned tree on its branch and checks it with 3.2. The user creates a new empty repo; Claude Code gives the commands to copy the tree in as one commit (`git archive` of the cleaned branch → `git init` → one commit → push to the new repo). The old repo stays private (archive it on GitHub), so its history is never published. Steps below are kept only for reference.

If 3.2 found a real secret anywhere in history:

1. Stop and write the list into the report. Ask the user.
2. On yes: work in a **fresh mirror clone** (`git clone --mirror`), never the working repo. Keep an untouched backup of the mirror.
3. `git filter-repo --replace-text ../scan/replacements.txt` (lines like `literal:<secret>==>REDACTED`, file outside the repo, deleted after) and `--invert-paths --path <file>` for files that must vanish completely (key files, dumps).
4. Re-run 3.2 on the rewritten mirror: zero real findings.
5. Tell the user the exact commands to force-push, and what it breaks: every other clone (every machine building the app from source) must re-clone; open PRs and old release tags point to rewritten commits.
6. Alternative to suggest when history doesn't matter: publish as a **new repo with one squashed initial commit** of the cleaned tree. Simpler and safer. The user chooses.

### 3.6 Rotation list (the user does this)

**The repo is private** and its history won't be published (3.5 decision), so secrets found only in old history don't need to be changed before release. Anything still in the cleaned tree must be removed and changed. Still recommended: change the MySQL password once, since it sat in plain text in the code.

The report lists every real secret found, with what to do. Expected:

| Secret | Action |
| --- | --- |
| MySQL password(s) | Change them; give the app a new least-privilege user (5.4) |
| User password hashes in history | Each user sets a new password (bcrypt hashes can be cracked offline if passwords are weak) |
| Update signing key, if ever committed | Make a new key pair; ship the new public key in 1.0.0. Old installs need one manual update (the update doc's key-rotation steps). |
| GitHub tokens | Revoke and re-create with minimum scope |

**If the repo is already public**, rotate everything found regardless of the history rewrite: assume it was copied.

## 4. Generalize: nothing tailored to one homelab

The public app must work for anyone, with any database, users, printers and layout. The original owner's setup keeps working through config (4.3).

### 4.1 Private terms: find and replace

Keep this list in `../scan/private-terms.txt` (**outside** the repo, one regex per line) and grep the tree and history for it. After step 4, the tree grep must find nothing except in allowed places (last column).

| Private term | Where it shows up | Replace with | Allowed after? |
| --- | --- | --- | --- |
| The owner's database IP and private subnet | defaults, launchers, docs, tests | no default host; docs use `db.example.lan` | no |
| DB name `auth`, table `users`, its columns as hard-coded | auth code, docs | configurable auth source (4.2) | as a documented *example* only |
| Real usernames of the owner's household | tests, docs examples (e.g. "<user> filled HL-000612"), seeds | `alice`, `bob`, `carol`, `dave` | no |
| GitHub user / repo of the upstream project | update URL, README, About | config value `update.repo`; default = the official upstream repo | yes, as the upstream default and in README/LICENSE |
| Real hostnames (agent names) | docs, tests | `workstation-1`, `label-agent` | no |
| Real location codes of the owner's rooms and racks | docs, demo data, tests | `LAB-RACK-A`, `OFFICE-SHELF-2` | no |
| Shop/vendor names and order numbers tied to the owner | docs | "Order 1234" | no |
| Personal home-directory paths (macOS, Windows, Linux) | launchers, Gradle, docs | `$HOME`, `%USERPROFILE%`, relative paths | no |
| Real serial numbers, MAC addresses, purchase prices from the owner's inventory | fixtures, screenshots, docs | made-up values (`SN-TEST-0001`, `02:00:00:00:00:01`) | no |
| Polish-only UI strings hard-coded in Java | UI code | resource bundles (`messages.properties` EN default + `messages_pl.properties`) | yes, in `messages_pl` |
| Notes about the AltGr / Polish keyboard | menus doc, code comments | keep, written generally: "layouts with AltGr (Polish, German, …)" | yes |
| Specific printers (DYMO LabelManager 280, Zebra 40 × 25 mm) | code, docs | keep as **supported printers**, but nothing assumes they exist: no default printer, the 40 × 25 mm size is a template preset among others | yes, as supported models |

### 4.2 Make it configurable (code)

| Area | Today (tailored) | Public |
| --- | --- | --- |
| Database | fixed host | Setup wizard on first run: host, port, DB name, user, password, TLS mode, **Test connection**, then **Create schema** (Flyway) if empty. Same in CLI: `inv setup`. |
| Login source | external `auth.users` table with `$2y$` hashes | `auth.mode = "builtin"` (default): a `users` table in the app's own DB, created by Flyway, first admin made in the wizard. `auth.mode = "external-table"`: DB, table and column names configurable (`auth.table`, `auth.col_username`, `auth.col_hash`), read-only access. bcrypt `$2a/$2b/$2y` all accepted. |
| Roles | per known username? (check) | Roles stored per user in the app DB, assigned in Settings → Users |
| Tag prefix | `HL` | Default `INV`, set in the wizard and changeable any time in Settings → Labels → Prefix. A change applies to new codes only: printed codes keep theirs. Existing installs keep `HL` (4.3). |
| Printers | assumed DYMO + Zebra | None configured at start. **Settings → Printers → Add** with detection (USB HID for DYMO, IP/port for Zebra, or PDF). |
| Agent names, blank-label printer, locale, date format | fixed | Settings, with neutral defaults (system locale, ISO dates) |
| Update source | owner's repo + key | `update.repo`, `update.public_key` (forks set their own; docs/updating.md explains making a key) |
| Categories, locations, statuses | seeded from the owner's setup? (check) | Seeds are generic (Computers, Network, Storage, Power, Cables, Peripherals). Locations: none; the wizard offers to create "Main site". |

**Language** (7.3): English is the default. **Settings → General → Language**: System · English · Polski, also on the setup wizard's first page and as `ui.language` in config. Takes effect after a restart (with a "Restart now" button). Every UI string goes through resource bundles: `messages.properties` (English) and `messages_pl.properties` (Polish). A test fails if a key is missing from either file. Number and date formats follow the chosen language.

### 4.3 Keep the existing install working

Today some settings are written into the code: the database address and login, the separate `auth` database with its `users` table, the `HL` prefix, and the update repo and key. **All of them are removed from the code** (decision, 7.3). No migration, no ready-made config file: every user, the original owner included, fills them in once.

- No personal value stays anywhere in the repo, not even in a migration class or a build property.
- On first start with no `config.toml`, the **setup wizard** (4.2) opens. Pages:
  1. **Language** (English / Polski)
  2. **Database**: host, port, DB name, user, password, TLS mode · **Test connection**. An existing HomelabInv schema is detected and used as is (no data touched); an empty DB gets **Create schema**.
  3. **Logins**: *Built-in users* (create the first admin) or *Use an existing users table* (database, table, username column, hash column · **Test login**).
  4. **Labels**: prefix (default `INV`; an existing DB shows the prefix already in use, e.g. `HL`, and keeps it).
  5. **Updates**: on/off. Repo and public key default to the official release; forks change them in Settings.
  6. **Summary** · **Finish**: writes `config.toml`, password to the keychain.
- The CLI has the same steps: `inv setup` (interactive) or flags/env vars for scripts.
- Everything can be changed later in **Settings** (DB connection needs a restart).
- Printers, categories, locations and items live in the database, so connecting to an existing DB brings them all back.
- Flyway migrations for the public schema must apply cleanly to **both** an empty DB and an existing DB. Test both (5.5).

### 4.4 Docs

- Every spec doc in `docs/design/` gets the 4.1 replacements. Example dialogue keeps its meaning with the new names ("carol filled INV-000612 a moment ago").
- `HL-` codes in examples become `INV-` where they show defaults; where a doc explains prefixes, keep both.
- Remove anything describing the owner's specific rooms, racks, shopping, or people.
- Screenshots: made from a **demo database** (`scripts/demo-data.sql` or `inv demo seed`) with made-up items, never the real one.
- This doc (`RELEASE-PREP.md`) also goes through 4.1 before it's committed: the table above keeps the term **types**, not the literal private values (those live only in `../scan/private-terms.txt`).

## 5. Vulnerability scanning

Two halves: tools (5.1–5.3) and a manual review of the risky parts of this app (5.4). Every finding goes in the report with severity, file, and what was done.

### 5.1 Tools (run locally, then in CI)

| Tool | Finds | Command |
| --- | --- | --- |
| OWASP Dependency-Check (Gradle plugin) | known CVEs in dependencies | `./gradlew dependencyCheckAggregate` (fail on CVSS ≥ 7) |
| OSV-Scanner | CVEs, second opinion | `osv-scanner scan source -r .` |
| SpotBugs + FindSecBugs | SQL injection, path traversal, weak crypto, unsafe deserialization in Java | `./gradlew spotbugsMain` |
| Semgrep (`p/java`, `p/secrets`, `p/owasp-top-ten`) | risky patterns | `semgrep scan --config p/java --config p/owasp-top-ten --metrics=off` |
| CodeQL (`java-kotlin`, security-extended) | data-flow issues | GitHub workflow (5.3) |
| ShellCheck / PSScriptAnalyzer | launcher script bugs (quoting, injection) | `shellcheck scripts/*.sh` |
| Gradle dependency verification | tampered dependencies | `./gradlew --write-verification-metadata sha256 help`, commit `gradle/verification-metadata.xml` |
| Gradle wrapper validation | a swapped wrapper jar | `gradle/actions/wrapper-validation` in CI |

- The Dependency-Check NVD API key is the user's: read from `NVD_API_KEY` env, never written to a file. Without one it still runs (slowly).
- Semgrep with `--metrics=off` and no login, so no code leaves the machine.

### 5.2 Triage

| Severity | Rule |
| --- | --- |
| Critical / High | Fix before release. If no fix exists: mitigate (not reachable, config off) and explain in the report. |
| Medium | Fix if cheap, else a GitHub issue draft in the report |
| Low / false positive | Suppress with a comment (`dependency-check-suppressions.xml`, `@SuppressFBWarnings(justification=…)`, `# nosemgrep: reason`) |

Updating a dependency: smallest version that fixes it, run all tests, note it in the CHANGELOG.

### 5.3 CI workflows

- `ci.yml` (push, PR): build, tests (Testcontainers MySQL 8), Spotless check, SpotBugs, ShellCheck, wrapper validation.
- `security.yml` (push to main, PR, weekly cron): gitleaks, Dependency-Check, OSV-Scanner, CodeQL. Results as SARIF to code scanning.
- All actions pinned to a **commit SHA** with the version in a comment. `permissions:` minimal per job (`contents: read`, plus `security-events: write` only where SARIF is uploaded).
- No secrets used in PR workflows from forks (`pull_request`, never `pull_request_target`).

### 5.4 Manual review checklist (this app's risky parts)

| Area | Check | Expected |
| --- | --- | --- |
| SQL | every query in Jdbi uses bind parameters; grep for string concatenation into SQL, `ORDER BY` from user input (F-12 sortable columns) | Sort columns from an allow-list map, never raw text |
| ZPL | user text (names, notes, codes) printed on the Zebra | Escaped: `^` and `~` can't start commands; use `^FH` hex escaping for every field; length limits |
| DYMO / HID | data sent to the device | Only from the rendering code, bounded sizes |
| Pebble templates | label/report templates users can edit | Autoescape on, strict mode, no access to Java classes or methods beyond a whitelisted model |
| Files | attachments, photos, import, export, PDF output, config paths | Stored under app-chosen names (UUID), never user-given paths; no `..`; size limits; image decoding guarded against decompression bombs |
| CSV export | spreadsheet formula injection | Cells starting with `=`, `+`, `-`, `@`, tab or CR are prefixed with `'` |
| CSV/JSON import | malformed input | Streaming parser, row limit, clear errors, no partial writes without a confirm |
| Self-update | download + replace of the app | Ed25519 signature checked **before** anything is unpacked or run; manifest version can't go backwards (downgrade); HTTPS only; zip entries checked (zip slip); temp files in a private dir |
| Auth | login | bcrypt via password4j only; constant-time compare; failed-login delay/lockout per user; no "user not found" vs "wrong password" difference; passwords never logged |
| Sessions / roles | permission checks | Checked in the **service layer** (core), not only by hiding buttons, so CLI and agent get the same checks |
| DB account | grants | Docs give a least-privilege user: app DB `SELECT, INSERT, UPDATE, DELETE` (+ DDL only for a separate migration user or at setup); external auth DB `SELECT` on one table |
| DB transport | TLS | `sslMode` configurable, default `PREFERRED`; docs recommend `VERIFY_IDENTITY` |
| Print agent | `label_jobs` queue | Agent only prints rendered jobs of known types; no shell commands; job payload size limit |
| Logs | content | No passwords, hashes, tokens, or full config dumps; log files `600` |
| Launcher scripts | quoting, `PATH` | Quoted variables, absolute tool paths where possible, no `eval` |
| Dependencies | unused ones | Removed (smaller attack surface) |

### 5.5 Tests added by this step

- ZPL escaping: names containing `^XA`, `~JR`, newlines, emoji → printed literally.
- CSV export: `=HYPERLINK(…)` comes out as text.
- Sort column injection: `?sort=name;DROP` style input is refused.
- Update: bad signature, older version, and zip-slip archive are all refused.
- Flyway on empty DB and on a copy of the old schema (4.3).

## 6. Release build and GitHub release

### 6.1 `release.yml`

Triggered by pushing a tag `v*` (the user pushes it) or manually (`workflow_dispatch`, makes a draft only).

| Job | Runs on | Produces |
| --- | --- | --- |
| build-macos | `macos-14` (Apple Silicon) + `macos-13` (Intel) | jpackage app-image zipped, `.dmg` |
| build-windows | `windows-latest` | app-image zip, `.msi` (per-user install, as in the update doc) |
| build-linux | `ubuntu-latest` | app-image `tar.gz`, `.deb` |
| cli | `ubuntu-latest` | `homelabinv-cli-<ver>.jar` (needs a Java 21 runtime) |
| checksums | after all | `SHA256SUMS.txt` |
| draft | after all | **Draft** GitHub release with all files and notes from `CHANGELOG.md` |

- Builds use the JDK from `actions/setup-java` (Temurin 21), pinned by SHA (5.3).
- Each build runs the tests again before packaging.
- Build provenance: `actions/attest-build-provenance` on every file (lets users check where it came from).
- No code signing certificates are assumed: unsigned macOS/Windows builds are documented in `docs/install.md` (Gatekeeper "Open anyway", SmartScreen "Run anyway"). Adding Apple notarization / Windows signing is an open question (7.3).

### 6.2 Update manifest signing

**Decision: option A, sign offline** (7.3). The private key stays on the user's Mac, never in GitHub. Per release it's one command and one upload. Claude Code adds `inv release sign` and documents it in `docs/updating.md`.

The self-update manifest must be signed with the Ed25519 private key. Two options, the user chooses (7.3):

| Option | How | Risk |
| --- | --- | --- |
| **A. Sign offline** (recommended) | CI makes the draft + `manifest.json`. The user downloads it, runs `inv release sign manifest.json` with the key on their machine, uploads `manifest.json.sig` to the draft, then publishes. | Key never leaves the user's machine |
| B. Sign in CI | Key in a GitHub **environment** secret with required reviewer; signing job runs only on tags | A leaked workflow could use the key |

The app refuses an update without a valid signature (5.4), so a published release without `.sig` simply isn't offered as an update.

### 6.3 What Claude Code does and doesn't do

- Does: write the workflows, test them on its branch with `workflow_dispatch` **if** the user allows pushing the branch, write release notes, bump the version.
- Doesn't: push tags, publish the release, add secrets, enable GitHub settings. These go into the report as a checklist for the user (7.1).

### 6.4 Release notes (from CHANGELOG)

- Short intro: what HomelabInv is.
- Highlights: inventory and locations, racks, label printing (DYMO, Zebra, PDF), pending labels, reassigning labels, linking items, scan modes, CLI, self-update.
- Requirements and install links.
- Checksums and how to verify (`shasum -a 256 -c SHA256SUMS.txt`, `gh attestation verify`).
- Known issues (from the report).

## 7. Report, acceptance checks, open questions

### 7.1 `RELEASE-REPORT.md` (written last, **not committed**: kept outside the repo in `../scan/`)

1. **Summary**: ready / not ready, in one line.
2. **Removed files** (2.1).
3. **Secrets**: each one redacted (1.2), where (tree / history: which commits), status. Then the **rotation list** for the user (3.6).
4. **History rewrite**: needed or not; if yes, the exact commands and the squash-repo alternative (3.5).
5. **Generalized**: what became configurable (4.2), the term grep result (4.1), how the existing install migrates (4.3).
6. **Vulnerabilities**: table of findings (tool, severity, location, fixed / mitigated / suppressed and why).
7. **Please check**: anything unsure (1.2).
8. **Checklist for the user**, in order:
   - [ ] Change the MySQL password (3.6), then run the setup wizard once on each computer (4.3)
   - [ ] Check the LICENSE and NOTICE files (Apache-2.0)
   - [ ] Create the new empty repo and push the squashed commit; archive the old repo
   - [ ] Enable secret scanning + push protection, Dependabot alerts, private vulnerability reporting, branch protection on main
   - [ ] Set up signing (6.2)
   - [ ] Push the tag, check the draft release, sign the manifest, publish
   - [ ] Make the repo public

### 7.2 Acceptance checks (all must pass before step 7)

- [ ] gitleaks + TruffleHog + project greps: **0 real secrets** in the tree (and in history, after 3.5).
- [ ] Private-term grep (4.1): 0 hits outside allowed places.
- [ ] Fresh clone on a machine with no config: build passes, all tests pass, app starts into the setup wizard, a demo DB works end to end (add item, print to PDF, pending label fill).
- [ ] The existing install, after updating: starts without any manual config, same items, same users, same prefix.
- [ ] No open Critical/High from 5.1; each Medium has a fix or an issue draft.
- [ ] Every checklist item in 5.4 checked, with notes.
- [ ] CI green on the branch; `release.yml` draft run produces all files + checksums.
- [ ] README quick start followed word by word on macOS works.
- [ ] No build output, IDE files or logs tracked (`git ls-files` review).

### 7.3 Decisions

| Question | Decision |
| --- | --- |
| License | **Apache-2.0** + NOTICE file. Anyone can use, change and share the code; copies and forks must keep the license and NOTICE (crediting buba0) and say which files they changed. |
| History | **New repo with one squashed commit** (3.5). Old repo stays private. |
| Repo public already? | **No, private.** Old-history secrets needn't be changed before release (3.6). |
| Default prefix | **INV**, changeable in the wizard and in Settings (4.2) |
| Update signing | **Offline on the user's Mac** (6.2 A). Apple/Windows code signing: later. |
| Existing install | **Nothing in code: every user fills settings in the setup wizard** (4.3) |
| UI language | **English default, Polish selectable** (4.2) |

Still open: none. Ask the user only about things in the report's "Please check".
