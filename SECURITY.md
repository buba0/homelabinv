# Security policy

## Supported versions

Security fixes go into the latest release. The self-update offers it to every install, so please
stay on the newest version.

| Version | Supported |
| --- | --- |
| latest 1.x release | yes |
| older releases | no: update first |

## Reporting a vulnerability

**Please report vulnerabilities privately, not in a public issue.**

Use GitHub's private vulnerability reporting: on the repository page open **Security →
Report a vulnerability** (https://github.com/buba0/homelabinv/security/advisories/new).

Please include:

- the version (`inv --version` or Help → About) and OS,
- what an attacker can do and what they need (network access to the database, a login, a
  malicious label template, a crafted CSV or update file, …),
- steps or a proof of concept to reproduce it.

You should get an answer within a week. Once a fix is released, the advisory is published and
you are credited unless you'd rather not be.

## Scope notes

- HomelabInv's programs connect straight to MySQL: anyone with the database account's password
  has that account's rights. Give the app a least-privilege account (see `docs/install.md`).
- Updates are only installed when their manifest is signed with the release key (see
  `docs/updating.md`). A way around that check is a vulnerability.
