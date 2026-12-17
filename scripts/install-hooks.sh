#!/usr/bin/env bash
# Installs a git pre-commit hook that runs gitleaks on the staged changes (RELEASE-PREP 3.4).
# Run once per clone: scripts/install-hooks.sh
# Needs gitleaks 8.25+ on PATH (https://github.com/gitleaks/gitleaks/releases).
set -euo pipefail

top="$(git rev-parse --show-toplevel)"
hooks="$(git rev-parse --git-path hooks)"
mkdir -p "$hooks"
hook="$hooks/pre-commit"

if [ -e "$hook" ] && ! grep -q 'homelabinv-gitleaks-hook' "$hook"; then
  echo "error: $hook exists and isn't ours; add this line to it instead:" >&2
  echo "  gitleaks git --pre-commit --staged --redact --no-banner --config \"\$(git rev-parse --show-toplevel)/.gitleaks.toml\"" >&2
  exit 1
fi

cat > "$hook" <<'HOOK'
#!/usr/bin/env bash
# homelabinv-gitleaks-hook: stop commits that contain secrets (installed by scripts/install-hooks.sh)
set -euo pipefail
if ! command -v gitleaks >/dev/null 2>&1; then
  echo "pre-commit: gitleaks is not installed; see CONTRIBUTING.md (or commit with --no-verify)" >&2
  exit 1
fi
top="$(git rev-parse --show-toplevel)"
exec gitleaks git --pre-commit --staged --redact --no-banner --config "$top/.gitleaks.toml" "$top"
HOOK
chmod +x "$hook"
echo "Installed $hook (gitleaks on staged changes, config $top/.gitleaks.toml)"
if ! command -v gitleaks >/dev/null 2>&1; then
  echo "warning: gitleaks isn't on PATH yet; the hook will refuse commits until it is" >&2
fi
