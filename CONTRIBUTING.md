# Contributing to HomelabInv

Thanks for helping. Bug reports, fixes and features are all welcome. For anything bigger than a
small fix, please open an issue first so we can agree on the approach.

## Build and test

Needs a JDK 21 and Docker (for the database tests).

```bash
./gradlew build            # compile, Spotless check, unit tests, Testcontainers tests
./gradlew spotlessApply    # format the code (google-java-format)
./gradlew check            # everything CI runs on the code
```

- The code compiles with `-Xlint:all -Werror`: a new warning fails the build.
- Database tests start `mysql:8.4` with [Testcontainers](https://testcontainers.com/); they never
  touch a real database. Make test users and password hashes in the test itself.
- The desktop GUI tests need a display. On a headless Linux machine:

  ```bash
  Xvfb :99 -screen 0 1600x1000x24 &
  DISPLAY=:99 openbox &          # a window manager gives dialogs focus like a real desktop
  DISPLAY=:99 ./gradlew build
  ```

## Running against a test database

Start a throwaway MySQL and point the app at it; the setup wizard creates the schema (use
`root` / `dev` as the schema account on the Database page):

```bash
docker run --rm -d --name hlinv-dev -p 3306:3306 \
  -e MYSQL_ROOT_PASSWORD=dev -e MYSQL_DATABASE=homelabinv mysql:8.4
./gradlew :desktop:run
```

Never use a database with real data for development.

## Code style

- Formatting is Spotless with google-java-format; run `./gradlew spotlessApply` before you commit.
- Every dependency version lives in `gradle/libs.versions.toml`.
- Swing code stays in `desktop/`, command-line code in `cli/`, everything shared (database,
  services, printing, update) in `core/`. Permission checks belong in `core`, so the CLI and
  agent get the same rules as the desktop.
- SQL always uses bind parameters; sortable columns come from an allow-list.
- The design docs in `docs/design/` describe how things should work. When you change behaviour,
  update the matching section.

## Commits and pull requests

- Small commits, one topic each, with [Conventional Commits](https://www.conventionalcommits.org/)
  style messages: `feat: …`, `fix: …`, `docs: …`, `test: …`, `chore: …`, `ci: …`,
  `fix(security): …`.
- Add a line to the top section of `CHANGELOG.md` for anything a user would notice.
- A pull request needs: tests for the change, docs updated, `./gradlew build` passing, and no
  secrets, personal hostnames, IP addresses or real inventory data in code, tests or docs.

## Secret scanning before you commit

The repository has a [gitleaks](https://github.com/gitleaks/gitleaks) configuration
(`.gitleaks.toml`). Install gitleaks 8.25 or newer and the pre-commit hook once per clone:

```bash
scripts/install-hooks.sh
```

The hook runs `gitleaks git --pre-commit --staged` and stops a commit that contains something
that looks like a password, token or private key. To scan the whole working tree by hand:

```bash
gitleaks dir --config .gitleaks.toml --redact .
```

If it flags a false positive, add a narrow allowlist entry with a comment to `.gitleaks.toml`
rather than skipping the hook.

## Reporting security problems

Please don't open a public issue: see [SECURITY.md](SECURITY.md).

## License

By contributing you agree that your contributions are licensed under the Apache License 2.0
(see [LICENSE](LICENSE)).
