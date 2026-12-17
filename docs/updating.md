# Updating and release signing

## How the self-update works

The desktop app, the `inv` CLI and the print agents check the GitHub Releases of the repository
in the setting `update.repo` (default: the official repository) at most every 6 hours, through
one shared result in the database. When a newer release exists:

- the desktop shows an **Update x.y.z** badge in the status bar. **Update and restart**
  downloads it, checks it, swaps the app folder and restarts; if the new version doesn't start,
  the old one comes back by itself. **Help → About → Roll back** goes back one version.
- `inv update check` exits 8; `inv update apply` downloads, verifies, smoke-tests and switches;
  `inv update rollback` goes back.
- Agents update themselves in a quiet window (`update.agent_window`, default 03:00–05:00), only
  for releases that are a day old, need no database migration and keep the MAJOR version.

Updates only go **upward**: an older release is never offered, whatever its tag says.

Settings: `update.enabled = false` turns all checks off, `update.channel = beta` offers
pre-releases, `update.proxy` sets an HTTPS proxy. The full list is in
[design/SPEC-UPDATE.md](design/SPEC-UPDATE.md) section 8.1.

A build from source (`0.0.0-dev+<commit>`) never updates itself.

## What is checked

Every release carries two extra files:

| File | Content |
| --- | --- |
| `update-manifest.json` | Version, schema version, notes and the name, size and SHA-256 of every release file |
| `update-manifest.json.sig` | Ed25519 signature of the exact manifest bytes, base64 |

Before anything is downloaded, the app checks the signature against the **public key built into
the app** (`core/src/main/resources/update/update-signing-pub.pem`) and that the manifest's
version matches the release tag. Every downloaded file must then match the size and SHA-256 in
the manifest before it is unpacked or run. HTTPS alone isn't trusted: a release without a valid
`.sig` is simply never offered as an update.

## How releases are signed (maintainers)

The private signing key never goes to GitHub. CI builds everything and creates a **draft**
release with an unsigned `update-manifest.json`; the maintainer signs it offline:

1. Push the tag `vX.Y.Z` (after the `## X.Y.Z` section is in `CHANGELOG.md`). The release
   workflow builds the files, checksums, provenance and the manifest, and makes a draft release.
2. Download `update-manifest.json` from the draft.
3. Sign it on your own machine:

   ```bash
   inv release sign update-manifest.json --key ~/path/to/update-signing-key.pem
   ```

   This writes `update-manifest.json.sig`. It refuses to write anything unless the signature
   verifies with the public key built into that `inv`, so a wrong key can't slip through. For a
   key with a passphrase it asks for it (or reads it with `--passphrase-stdin`).
4. Upload `update-manifest.json.sig` to the draft, check the notes and files, then publish.

Don't edit `update-manifest.json` after signing: any change, even whitespace, breaks the
signature.

## Your own key (forks)

A fork that publishes its own releases needs its own key pair, because only the upstream
maintainer has the upstream private key.

1. Make a key pair on a trusted machine (keep the private key out of the repository; `*.pem` is
   in `.gitignore`):

   ```bash
   openssl genpkey -algorithm ed25519 -aes256 -out update-signing-key.pem   # asks for a passphrase
   openssl pkey -in update-signing-key.pem -pubout -out update-signing-pub.pem
   ```

   Keep a backup of the private key (e.g. in a password manager). Losing it means users have to
   reinstall by hand once.
2. Replace `core/src/main/resources/update/update-signing-pub.pem` with your public key and
   build. Your builds now trust only your key.
3. Point `update.repo` at your repository (Settings → Updates, or the `update.repo` setting).
4. Sign each release with `inv release sign` as above, using an `inv` built from your fork, or
   pass `--public-key update-signing-pub.pem` to check against your key explicitly.

### Rotating the key

`update-signing-pub.pem` may hold several `PUBLIC KEY` blocks; a release signed by any of them
is accepted. To rotate: ship a release (signed with the old key) whose PEM file holds both the
old and the new public key; sign the releases after that with the new key; drop the old key from
the file a release or two later. Installs that skipped the rotation release need one manual
update.

If the private key leaks: make a new pair, ship the new public key in a release, and tell users
to reinstall by hand once, since the leaked key could sign a fake update.
