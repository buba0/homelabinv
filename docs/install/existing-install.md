# Moving an existing install to this version

Versions before the public release had their database address, login table and update source
built in. This version has none of that in the program: **every computer runs the setup wizard
once** after updating. Nothing in the database changes except the schema upgrade (V18 adds the
built-in users table; existing data, users, roles, printers and codes stay).

Before you start, have at hand:

* the database server name or address, port, database name, the app account and its password,
  and the TLS mode you used (the wizard fills these in from an old `config.properties` in the same
  folder if there is one);
* the migration account (`db.migrate_user`) if this computer should upgrade the schema; otherwise
  run `inv db migrate` once with that account first;
* the database and table your logins come from, and its username and hash columns;
* your username and password (for **Test login**);
* if you update from your own repository: its `owner/name`, and the signing key file if you
  sign releases with your own key.

## The wizard, page by page

1. **Language**: as you like.
2. **Database**: enter the connection and click **Test connection**. The wizard reports
   *HomelabInv database found* (it is used as it is) or *needs upgrading*: enter the migration
   account and click **Upgrade schema**.
3. **Logins**: choose **Use an existing users table**. The fields are pre-filled from the
   database's own earlier settings; check them (database, table, username column, password hash
   column, id column; leave *Active column* empty if your table has none). Enter your username
   and password and click **Test login**.
   Don't choose *Built-in users* unless you want to move everyone to new HomelabInv passwords: the
   existing roles belong to the external logins.
4. **Labels**: shows the prefix already in use; it is kept.
5. **Updates**: on. If your releases come from your own repository, enter it under *Release
   repository* (and your key file under *Signing key file* if you sign with your own key). A
   private repository still needs the shared `update.github_token` setting (Settings → Updates),
   which stays in the database.
6. **Summary → Finish**: writes `config.toml`; the password goes to the OS keychain.

The old `config.properties` is not read again and not deleted. Once the new version works,
delete it yourself: it holds the database password in plain text.

On a computer without a desktop (a print agent), use `inv setup` with the same choices, e.g.
`inv setup --auth external-table --auth-db <db> --auth-table <table>`, or set the
`HOMELABINV_*` environment variables in the service's environment file.
