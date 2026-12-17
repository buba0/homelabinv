#!/usr/bin/env bash
# HomelabInv database server: installs and configures MySQL 8, creates the databases, the
# accounts and the schema, and the first admin login. Run it on the Linux machine that will hold
# the data (Ubuntu 22.04+, Debian 12+, Fedora, RHEL/Rocky/Alma 9+). Run it again to repair: it
# keeps existing passwords and data.
#
#   sudo bash server-install.sh            install / repair / upgrade
# It installs itself as /usr/local/sbin/homelabinv-server, so afterwards:
#   sudo homelabinv-server add-user anna editor   add a login (viewer | editor | admin)
#   sudo homelabinv-server passwd anna            set a login's password
#   sudo homelabinv-server                        repair / upgrade (rebuild inv, migrate)
#
# One line (private repo, gh logged in):
#   gh api -H "Accept: application/vnd.github.raw" /repos/buba0/homelabinv/contents/install/server-install.sh | sudo bash
#
# Options (environment variables):
#   HLINV_SUBNET='192.168.1.%'  hosts allowed to connect (MySQL host pattern; default: this
#                               machine's /24, e.g. 192.168.1.%). Use '%' for anywhere.
#   HLINV_BIND=0.0.0.0          address MySQL listens on (default 0.0.0.0, all interfaces)
#   HLINV_ADMIN_USER / HLINV_ADMIN_PASSWORD   first admin login (asked for when not set)
#   HLINV_BACKUP_DIR=/var/backups/homelabinv  nightly dump folder; HLINV_NO_BACKUP=1 skips it
#   HLINV_SRC=/path/to/homelabinv   use a local source tree instead of cloning
#   HOMELABINV_REPO=buba0/homelabinv  HOMELABINV_REF=main   what to clone
#   HLINV_PASSWORD              password for add-user / passwd without asking (scripts)
#   MYSQL_ROOT_PASSWORD         only if MySQL's root needs a password (fresh installs don't)
#
# What ends up where:
#   /etc/homelabinv/secrets.env           generated database passwords (root only)
#   /etc/homelabinv/client-config.properties   what the desktop app's Connect wizard asks for
#   /etc/homelabinv/config.properties     the server's own CLI config (migrate account)
#   /opt/homelabinv                       the inv CLI (database upgrades, backups)
set -euo pipefail

say() { printf '\033[1m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[33mwarning:\033[0m %s\n' "$*" >&2; }
die() { printf '\033[31merror:\033[0m %s\n' "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

SELF=homelabinv-server
[ "$(id -u)" = 0 ] || die "run as root (sudo)"
[ "$(uname -s)" = Linux ] || die "this installer is for Linux"

ETC=/etc/homelabinv
SECRETS=$ETC/secrets.env
BASE=/opt/homelabinv
REPO="${HOMELABINV_REPO:-buba0/homelabinv}"
REF="${HOMELABINV_REF:-main}"
DB=homelabinv

# ------------------------------------------------------------------------- helpers

mysql_root() {
  if [ -n "${MYSQL_ROOT_PASSWORD:-}" ]; then
    MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --protocol=socket "$@"
  else
    mysql -uroot --protocol=socket "$@"
  fi
}

# "$1 -version" says Java $2 (output captured first: grep -q in a pipe trips pipefail)
java_is() {
  local v
  v="$("$1" -version 2>&1 || true)"
  [[ "$v" =~ version\ \"$2 ]]
}

gen_password() {
  local p
  p="$(openssl rand -base64 48 | tr -dc 'A-Za-z0-9')"
  printf %s "${p:0:28}"
}

valid_name() { [[ "$1" =~ ^[A-Za-z0-9_.-]{1,48}$ ]]; }

# bcrypt $2y$ cost 10, the format auth.users expects (SPEC 14.2)
bcrypt() { htpasswd -nbBC 10 x "$1" | cut -d: -f2-; }

ask_password() {
  local p1 p2
  [ -r /dev/tty ] || die "no terminal to ask for a password; set HLINV_ADMIN_PASSWORD"
  while true; do
    read -rsp "$1: " p1 </dev/tty; echo >&2
    read -rsp "Again: " p2 </dev/tty; echo >&2
    [ "$p1" = "$p2" ] || { warn "they don't match"; continue; }
    [ ${#p1} -ge 8 ] || { warn "use at least 8 characters"; continue; }
    [ "$(printf %s "$p1" | wc -c)" -le 72 ] || { warn "bcrypt reads only 72 bytes; use a shorter one"; continue; }
    printf %s "$p1"
    return
  done
}

restart_mysql() {
  if have systemctl && [ -d /run/systemd/system ]; then
    systemctl enable "$SERVICE" >/dev/null 2>&1 || true
    systemctl restart "$SERVICE"
  elif have service && service "$SERVICE" status >/dev/null 2>&1 || [ -x "/etc/init.d/$SERVICE" ]; then
    service "$SERVICE" restart >/dev/null 2>&1 || service "$SERVICE" start
  else
    # no service manager (containers, WSL): run mysqld ourselves
    mysqladmin -uroot --protocol=socket shutdown >/dev/null 2>&1 || true
    for _ in $(seq 1 30); do pgrep -x mysqld >/dev/null || break; sleep 1; done
    DATADIR="$(mysqld --verbose --help 2>/dev/null | awk '$1 == "datadir" {print $2}')"
    DATADIR="${DATADIR:-/var/lib/mysql}"
    mkdir -p /var/run/mysqld /run/mysqld "$DATADIR"
    chown mysql:mysql /var/run/mysqld /run/mysqld "$DATADIR" 2>/dev/null || true
    if [ ! -d "$DATADIR/mysql" ]; then
      mysqld --initialize-insecure --user=mysql >/dev/null 2>&1 || die "mysqld --initialize failed"
    fi
    nohup mysqld --user=mysql >/var/log/homelabinv-mysqld.log 2>&1 &
  fi
  for _ in $(seq 1 60); do
    mysql_root -e 'SELECT 1' >/dev/null 2>&1 && return
    sleep 1
  done
  die "MySQL didn't come back after the restart; see its log (journalctl -u $SERVICE)"
}

detect_distro() {
  . /etc/os-release
  if have apt-get; then
    PKG=apt
    SERVICE=mysql
    CNF_DIR=/etc/mysql/mysql.conf.d
  elif have dnf; then
    PKG=dnf
    SERVICE=mysqld
    CNF_DIR=/etc/my.cnf.d
  else
    die "unsupported distribution ($PRETTY_NAME); needs apt or dnf"
  fi
}

# ---------------------------------------------------------------------- user commands

add_user() {
  local name="$1" role="${2:-viewer}" pw
  valid_name "$name" || die "user names are 1-48 letters, digits, . _ -"
  case "$role" in viewer | editor | admin) ;; *) die "role is viewer, editor or admin" ;; esac
  pw="${3:-}"
  [ -n "$pw" ] || pw="$(ask_password "Password for $name")"
  local hash
  hash="$(bcrypt "$pw")"
  mysql_root <<SQL
INSERT INTO auth.users (username, password_hash) VALUES ('$name', '$hash')
  ON DUPLICATE KEY UPDATE password_hash = VALUES(password_hash);
INSERT INTO $DB.app_users (id, auth_user_id, username, role)
  SELECT UUID_TO_BIN(UUID()), u.id, u.username, '$role' FROM auth.users u WHERE u.username = '$name'
  ON DUPLICATE KEY UPDATE role = VALUES(role), active = TRUE;
SQL
  say "Login '$name' is ready ($role)"
}

set_password() {
  local name="$1" pw hash
  valid_name "$name" || die "user names are 1-48 letters, digits, . _ -"
  [ "$(mysql_root -N -e "SELECT COUNT(*) FROM auth.users WHERE username = '$name'")" = 1 ] \
    || die "no login '$name'"
  pw="${HLINV_PASSWORD:-}"
  [ -n "$pw" ] || pw="$(ask_password "New password for $name")"
  hash="$(bcrypt "$pw")"
  mysql_root -e "UPDATE auth.users SET password_hash = '$hash' WHERE username = '$name'"
  say "Password changed for '$name'"
}

case "${1:-install}" in
  add-user)
    [ -n "${2:-}" ] || die "usage: $SELF add-user <name> [viewer|editor|admin]"
    have htpasswd || die "run the installer first"
    add_user "$2" "${3:-viewer}" "${HLINV_PASSWORD:-}"
    exit 0
    ;;
  passwd)
    [ -n "${2:-}" ] || die "usage: $SELF passwd <name>"
    set_password "$2"
    exit 0
    ;;
  install) ;;
  *) die "unknown command '$1' (install, add-user, passwd)" ;;
esac

# ------------------------------------------------------------------------ 1. packages

detect_distro
say "Installing MySQL and tools ($PRETTY_NAME)"
if [ "$PKG" = apt ]; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  apt-get install -y -qq ca-certificates curl git openssl apache2-utils zstd tar gnupg cron >/dev/null
  if ! have mysqld; then
    POLICY="$(apt-cache policy mysql-server 2>/dev/null || true)" # no grep -q in a pipe: pipefail
    if [[ "$POLICY" =~ Candidate:\ [0-9] ]]; then
      apt-get install -y -qq mysql-server >/dev/null
    else
      # Debian ships MariaDB as "mysql"; HomelabInv needs MySQL 8, from Oracle's repository
      say "Adding the MySQL 8.4 repository (repo.mysql.com)"
      CODENAME="$(. /etc/os-release && echo "${VERSION_CODENAME:-bookworm}")"
      FLAVOUR="$(. /etc/os-release && echo "$ID")"
      case "$FLAVOUR" in ubuntu | debian) ;; *) FLAVOUR=debian ;; esac
      # the same key re-issued with a later expiry (the -2023 file expired 2025-10-22)
      curl -fsSL https://repo.mysql.com/RPM-GPG-KEY-mysql-2025 \
        | gpg --dearmor --yes -o /usr/share/keyrings/mysql.gpg
      echo "deb [signed-by=/usr/share/keyrings/mysql.gpg] http://repo.mysql.com/apt/$FLAVOUR $CODENAME mysql-8.4-lts" \
        >/etc/apt/sources.list.d/mysql.list
      apt-get update -qq
      apt-get install -y -qq mysql-community-server mysql-client >/dev/null
      CNF_DIR=/etc/mysql/mysql.conf.d
    fi
  fi
  if ! (have java && java_is java '2[1-9]'); then
    apt-get install -y -qq openjdk-21-jdk-headless >/dev/null 2>&1 || true
  fi
else
  # curl-minimal (RHEL, Rocky) provides curl and conflicts with the full package
  CURL=curl
  have curl && CURL=""
  dnf -y -q install ca-certificates $CURL git openssl httpd-tools zstd tar cronie mysql-server >/dev/null
  if ! (have java && java_is java '2[1-9]'); then
    dnf -y -q install java-21-openjdk-devel >/dev/null 2>&1 || true
  fi
fi
have mysqld || die "MySQL server didn't install"
MYSQL_VERSION="$(mysqld --version)"
[[ "$MYSQL_VERSION" =~ ([0-9]+\.[0-9]+\.[0-9]+) ]] && MYSQL_VERSION="${BASH_REMATCH[1]}"
case "$MYSQL_VERSION" in
  8.* | 9.*) ;;
  *) die "MySQL $MYSQL_VERSION found; HomelabInv needs MySQL 8.0 or newer (not MariaDB)" ;;
esac

# JDK 21 for building and running the CLI: the package above, else Eclipse Temurin
JAVA_HOME_FOUND=""
for c in "${JAVA_HOME:-}" /usr/lib/jvm/java-21-openjdk-* /usr/lib/jvm/java-21-openjdk "$BASE/jdk"; do
  if [ -n "$c" ] && [ -x "$c/bin/javac" ] && java_is "$c/bin/java" 21; then
    JAVA_HOME_FOUND="$c"
    break
  fi
done
if [ -z "$JAVA_HOME_FOUND" ]; then
  case "$(uname -m)" in x86_64 | amd64) ARCH=x64 ;; aarch64 | arm64) ARCH=aarch64 ;; *) die "unsupported CPU $(uname -m)" ;; esac
  say "Downloading JDK 21 (Eclipse Temurin) into $BASE/jdk"
  mkdir -p "$BASE/jdk"
  curl -fsSL "https://api.adoptium.net/v3/binary/latest/21/ga/linux/$ARCH/jdk/hotspot/normal/eclipse" \
    | tar -xz -C "$BASE/jdk" --strip-components 1
  JAVA_HOME_FOUND="$BASE/jdk"
fi
export JAVA_HOME="$JAVA_HOME_FOUND" PATH="$JAVA_HOME_FOUND/bin:$PATH"

# ---------------------------------------------------------------------- 2. MySQL config

BIND="${HLINV_BIND:-0.0.0.0}"
say "Configuring MySQL $MYSQL_VERSION (utf8mb4, UTC, full-text for short words, listening on $BIND)"
mkdir -p "$CNF_DIR"
cat >"$CNF_DIR/zz-homelabinv.cnf" <<CNF
# HomelabInv (SPEC 15.1). Written by install/server-install.sh.
[mysqld]
character-set-server     = utf8mb4
collation-server         = utf8mb4_0900_ai_ci
default_time_zone        = '+00:00'
max_allowed_packet       = 64M
innodb_ft_min_token_size = 2
bind-address             = $BIND
CNF
if [ "$PKG" = dnf ] && ! grep -qs 'includedir /etc/my.cnf.d' /etc/my.cnf; then
  echo '!includedir /etc/my.cnf.d' >>/etc/my.cnf
fi
restart_mysql
[ "$(mysql_root -N -e 'SELECT @@innodb_ft_min_token_size')" = 2 ] \
  || die "MySQL didn't pick up $CNF_DIR/zz-homelabinv.cnf"
[ "$(mysql_root -N -e "SHOW VARIABLES LIKE 'have_ssl'" | awk '{print $2}')" = YES ] \
  || warn "MySQL has no TLS certificates; clients need db.ssl_mode=DISABLED"

# -------------------------------------------------------------- 3. databases and accounts

mkdir -p "$ETC"
chmod 700 "$ETC"
if [ -f "$SECRETS" ]; then
  # shellcheck source=/dev/null  # generated on this server (passwords), not in the repo
  . "$SECRETS"
fi
APP_PASSWORD="${APP_PASSWORD:-$(gen_password)}"
MIGRATE_PASSWORD="${MIGRATE_PASSWORD:-$(gen_password)}"
BACKUP_PASSWORD="${BACKUP_PASSWORD:-$(gen_password)}"
if [ -z "${SUBNET:-}" ]; then
  SUBNET="${HLINV_SUBNET:-}"
  if [ -z "$SUBNET" ]; then
    IP="$(ip -4 route get 1.1.1.1 2>/dev/null | grep -oP 'src \K[0-9.]+' || hostname -I | awk '{print $1}')"
    SUBNET="${IP%.*}.%"
  fi
fi
[[ "$SUBNET" =~ ^[0-9.%_]+$|^%$ ]] || die "HLINV_SUBNET looks wrong: $SUBNET (e.g. 192.168.1.%)"
umask 077
cat >"$SECRETS" <<ENV
# HomelabInv database passwords (generated by server-install.sh). Keep this file private.
APP_PASSWORD=$APP_PASSWORD
MIGRATE_PASSWORD=$MIGRATE_PASSWORD
BACKUP_PASSWORD=$BACKUP_PASSWORD
SUBNET='$SUBNET'
ENV
chmod 600 "$SECRETS"
umask 022

say "Creating databases and accounts (clients from $SUBNET)"
mysql_root <<SQL
CREATE DATABASE IF NOT EXISTS $DB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
-- logins (SPEC 14.1); HomelabInv only reads it. Kept if it already exists.
CREATE DATABASE IF NOT EXISTS auth CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE TABLE IF NOT EXISTS auth.users (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(48) COLLATE utf8mb4_unicode_ci NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- day-to-day account for the desktop app, the CLI and print agents
CREATE USER IF NOT EXISTS 'homelabinv_app'@'$SUBNET' IDENTIFIED BY '$APP_PASSWORD' REQUIRE SSL;
ALTER USER 'homelabinv_app'@'$SUBNET' IDENTIFIED BY '$APP_PASSWORD' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE ON $DB.* TO 'homelabinv_app'@'$SUBNET';
GRANT SELECT (id, username, password_hash) ON auth.users TO 'homelabinv_app'@'$SUBNET';

-- schema changes (inv db migrate, the desktop's "Migrate now")
CREATE USER IF NOT EXISTS 'homelabinv_migrate'@'$SUBNET' IDENTIFIED BY '$MIGRATE_PASSWORD' REQUIRE SSL;
ALTER USER 'homelabinv_migrate'@'$SUBNET' IDENTIFIED BY '$MIGRATE_PASSWORD' REQUIRE SSL;
GRANT ALL PRIVILEGES ON $DB.* TO 'homelabinv_migrate'@'$SUBNET';
CREATE USER IF NOT EXISTS 'homelabinv_migrate'@'localhost' IDENTIFIED BY '$MIGRATE_PASSWORD';
ALTER USER 'homelabinv_migrate'@'localhost' IDENTIFIED BY '$MIGRATE_PASSWORD';
GRANT ALL PRIVILEGES ON $DB.* TO 'homelabinv_migrate'@'localhost';
GRANT SELECT (id, username, password_hash) ON auth.users TO 'homelabinv_migrate'@'localhost';
CREATE USER IF NOT EXISTS 'homelabinv_migrate'@'127.0.0.1' IDENTIFIED BY '$MIGRATE_PASSWORD';
ALTER USER 'homelabinv_migrate'@'127.0.0.1' IDENTIFIED BY '$MIGRATE_PASSWORD';
GRANT ALL PRIVILEGES ON $DB.* TO 'homelabinv_migrate'@'127.0.0.1';
GRANT SELECT (id, username, password_hash) ON auth.users TO 'homelabinv_migrate'@'127.0.0.1';

-- nightly backups (SPEC 15.4)
CREATE USER IF NOT EXISTS 'homelabinv_backup'@'localhost' IDENTIFIED BY '$BACKUP_PASSWORD';
ALTER USER 'homelabinv_backup'@'localhost' IDENTIFIED BY '$BACKUP_PASSWORD';
GRANT SELECT, LOCK TABLES, SHOW VIEW, TRIGGER, EVENT ON $DB.* TO 'homelabinv_backup'@'localhost';
GRANT PROCESS ON *.* TO 'homelabinv_backup'@'localhost';
FLUSH PRIVILEGES;
SQL

# ------------------------------------------------------------- 4. CLI and the schema

WORK="$(mktemp -d /tmp/homelabinv-server.XXXXXX)"
trap 'rm -rf "$WORK"' EXIT
if [ -n "${HLINV_SRC:-}" ]; then
  say "Using the source in $HLINV_SRC"
  mkdir -p "$WORK/src"
  tar -C "$HLINV_SRC" --exclude=./.gradle --exclude='./*/build' --exclude=./build -cf - . \
    | tar -C "$WORK/src" -xf -
else
  say "Getting the source ($REPO @ $REF)"
  if have gh && gh auth status >/dev/null 2>&1; then
    gh repo clone "$REPO" "$WORK/src" -- --depth 1 --branch "$REF" -q
  else
    git clone -q --depth 1 --branch "$REF" "https://github.com/$REPO.git" "$WORK/src" \
      || die "can't clone $REPO (private repo: install gh and run 'gh auth login' first, or set HLINV_SRC)"
  fi
fi
cd "$WORK/src"
install -m 755 install/server-install.sh /usr/local/sbin/$SELF # for add-user, passwd, upgrades
VERSION="$(sed -n 's/^## \[\{0,1\}v\{0,1\}\([0-9][0-9.]*\).*/\1/p' CHANGELOG.md | head -1)"
[ -n "$VERSION" ] || VERSION=1.0.0
say "Building the inv CLI $VERSION (a few minutes the first time)"
chmod +x gradlew
./gradlew --no-daemon -q :cli:shadowJar -PappVersion="$VERSION"
mkdir -p "$WORK/pkg"
cp cli/build/libs/homelabinv-cli.jar "$WORK/pkg/homelabinv-cli-$VERSION.jar"
cp packaging/cli/install.sh packaging/cli/inv packaging/cli/update-guard.sh "$WORK/pkg/"
getent group plugdev >/dev/null || groupadd --system plugdev
sh "$WORK/pkg/install.sh" --system >/dev/null
# the launcher finds Java through JAVA_HOME; give it one that works for every user
cat >/usr/local/bin/inv <<SH
#!/bin/sh
JAVA_HOME="\${JAVA_HOME:-$JAVA_HOME}" exec $BASE/inv "\$@"
SH
chmod 755 /usr/local/bin/inv
cd /

umask 077
cat >"$ETC/config.properties" <<CFG
# HomelabInv CLI on the database server (written by server-install.sh)
db.host=127.0.0.1
db.port=3306
db.name=$DB
db.user=homelabinv_migrate
db.password=$MIGRATE_PASSWORD
db.ssl_mode=REQUIRED
db.migrate_user=homelabinv_migrate
db.migrate_password=$MIGRATE_PASSWORD
# logins come from the auth.users table this script manages (see add-user / passwd)
auth.mode=external-table
auth.db=auth
auth.table=users
CFG
umask 022

say "Creating the schema (inv db migrate)"
/usr/local/bin/inv --config "$ETC/config.properties" db migrate
/usr/local/bin/inv --config "$ETC/config.properties" db status || true

# ------------------------------------------------------------------ 5. first admin

ADMINS="$(mysql_root -N -e "SELECT COUNT(*) FROM $DB.app_users WHERE role = 'admin' AND active")"
if [ "$ADMINS" = 0 ]; then
  ADMIN_USER="${HLINV_ADMIN_USER:-}"
  if [ -z "$ADMIN_USER" ]; then
    [ -r /dev/tty ] || die "no terminal; set HLINV_ADMIN_USER and HLINV_ADMIN_PASSWORD"
    read -rp "Admin login name [admin]: " ADMIN_USER </dev/tty
    ADMIN_USER="${ADMIN_USER:-admin}"
  fi
  valid_name "$ADMIN_USER" || die "user names are 1-48 letters, digits, . _ -"
  say "Creating the admin login '$ADMIN_USER'"
  add_user "$ADMIN_USER" admin "${HLINV_ADMIN_PASSWORD:-}"
else
  say "An admin login already exists; add more with: sudo $SELF add-user <name> <role>"
fi

# --------------------------------------------------------------------- 6. backups

if [ -z "${HLINV_NO_BACKUP:-}" ]; then
  BACKUP_DIR="${HLINV_BACKUP_DIR:-/var/backups/homelabinv}"
  say "Nightly backup at 02:30 into $BACKUP_DIR (14 days kept)"
  mkdir -p "$BACKUP_DIR"
  chmod 700 "$BACKUP_DIR"
  umask 077
  cat >"$ETC/backup.cnf" <<CNF
[mysqldump]
user=homelabinv_backup
password=$BACKUP_PASSWORD
CNF
  umask 022
  cat >/etc/cron.d/homelabinv-backup <<CRON
# HomelabInv nightly dump (written by server-install.sh)
SHELL=/bin/sh
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
30 2 * * * root mysqldump --defaults-extra-file=$ETC/backup.cnf --single-transaction --hex-blob --no-tablespaces --default-character-set=utf8mb4 $DB | zstd -T0 -q > $BACKUP_DIR/homelabinv-\$(date +\%F).sql.zst && find $BACKUP_DIR -name '*.sql.zst' -mtime +14 -delete
CRON
  chmod 644 /etc/cron.d/homelabinv-backup
  # check the account works now rather than at 02:30
  mysqldump --defaults-extra-file="$ETC/backup.cnf" --single-transaction --no-tablespaces \
    --no-data "$DB" >/dev/null || warn "the backup account can't dump yet"
fi

# -------------------------------------------------------------------- 7. firewall

UFW="$(have ufw && ufw status 2>/dev/null || true)"
if [[ "$UFW" == *"Status: active"* ]]; then
  FROM="${SUBNET//%/0}"
  case "$SUBNET" in
    %) ufw allow 3306/tcp >/dev/null ;;
    *.%) ufw allow from "${FROM}/24" to any port 3306 proto tcp >/dev/null ;;
    *) ufw allow from "$FROM" to any port 3306 proto tcp >/dev/null ;;
  esac
  say "Firewall (ufw): MySQL allowed from $SUBNET"
elif have firewall-cmd && firewall-cmd --state >/dev/null 2>&1; then
  firewall-cmd -q --permanent --add-service=mysql && firewall-cmd -q --reload
  say "Firewall (firewalld): MySQL opened; narrow it to your network if this host is exposed"
fi

# ---------------------------------------------------------------------- 8. summary

HOST_IP="$(ip -4 route get 1.1.1.1 2>/dev/null | grep -oP 'src \K[0-9.]+' || hostname -I | awk '{print $1}')"
umask 077
cat >"$ETC/client-config.properties" <<CFG
# Enter these in the HomelabInv setup wizard (or: inv setup). On the Logins page choose
# "Use an existing users table": database auth, table users, columns username / password_hash.
db.host=$HOST_IP
db.port=3306
db.name=$DB
db.user=homelabinv_app
db.password=$APP_PASSWORD
db.tls=required
auth.mode=external-table
auth.db=auth
auth.table=users
# Admins only, for "Migrate now" after an upgrade:
# db.migrate_user=homelabinv_migrate
# db.migrate_password=$MIGRATE_PASSWORD
CFG
umask 022

cat <<DONE

$(say "HomelabInv database server is ready")
  MySQL $MYSQL_VERSION, database '$DB', clients allowed from $SUBNET
  Desktop connection details:  sudo cat $ETC/client-config.properties
    host $HOST_IP · port 3306 · database $DB · user homelabinv_app · TLS required
  Logins:  sudo $SELF add-user <name> [viewer|editor|admin]
           sudo $SELF passwd <name>
  Upgrades after a new release:  sudo $SELF   (rebuilds inv and migrates; keeps data)
  Passwords: $SECRETS (root only)
DONE
