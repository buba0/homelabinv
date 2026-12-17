package dev.homelabinv.core.update;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.semver4j.Semver;

/**
 * The running build's version and schema numbers, from {@code version.properties} written by the
 * build (SPEC-UPDATE 2.1, 6.1).
 */
public record AppVersion(
    String version, String commit, String builtAt, int schemaVersion, int minSchemaVersion) {

  private static final AppVersion CURRENT = load();

  public static AppVersion current() {
    return CURRENT;
  }

  static AppVersion load() {
    Properties p = new Properties();
    try (InputStream in = AppVersion.class.getResourceAsStream("/version.properties")) {
      if (in != null) {
        p.load(in);
      }
    } catch (IOException e) {
      // fall through to the dev defaults
    }
    int schema = Integer.parseInt(p.getProperty("schema_version", "0"));
    return new AppVersion(
        p.getProperty("version", "0.0.0-dev"),
        p.getProperty("commit", "unknown"),
        p.getProperty("built_at", "dev"),
        schema,
        Integer.parseInt(p.getProperty("min_schema_version", String.valueOf(schema))));
  }

  /** Parses a properties file's content (an unpacked app's jar entry, SPEC-UPDATE 4.3 step 5). */
  public static AppVersion parse(InputStream in) throws IOException {
    Properties p = new Properties();
    p.load(in);
    int schema = Integer.parseInt(p.getProperty("schema_version", "0"));
    return new AppVersion(
        p.getProperty("version", "0.0.0-dev"),
        p.getProperty("commit", "unknown"),
        p.getProperty("built_at", "dev"),
        schema,
        Integer.parseInt(p.getProperty("min_schema_version", String.valueOf(schema))));
  }

  public Semver semver() {
    return parseVersion(version);
  }

  /** Dev builds ({@code 0.0.0-dev+…}) never update themselves (2.1). */
  public boolean isDev() {
    return version.startsWith("0.0.0-dev");
  }

  /** Lenient SemVer parse ("v1.4.2" and "1.4.2" both work); null when not a version. */
  public static Semver parseVersion(String s) {
    if (s == null) {
      return null;
    }
    return Semver.parse(s.startsWith("v") ? s.substring(1) : s);
  }
}
