package dev.homelabinv.core.update;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.notify.NotificationService;
import dev.homelabinv.core.service.SettingsService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;
import org.semver4j.Semver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Update checks through the shared {@code update.cache} setting (SPEC-UPDATE 3.1–3.4): GitHub is
 * asked only when the cache is older than {@code update.check_hours} or the user asks.
 */
public final class UpdateChecker {
  private static final Logger LOG = LoggerFactory.getLogger(UpdateChecker.class);
  static final ObjectMapper JSON = new ObjectMapper();
  public static final String CACHE_KEY = "update.cache";

  /** The official releases; config.toml or the shared setting can point elsewhere. */
  public static final String DEFAULT_REPO = Upstream.REPO;

  /** Which program is asking. */
  public enum Program {
    DESKTOP,
    CLI,
    AGENT
  }

  /** The shared settings (8.1). */
  public record Settings(
      boolean enabled, String repo, String channel, String token, int checkHours, String proxy) {}

  /** Where a manifest asset can be downloaded from. */
  public record AssetRef(long id, String browserUrl, String apiUrl) {}

  /** The shared check result. {@code manifestJson}/{@code manifestSig} are re-verified on use. */
  public record Cache(
      Instant checkedAt,
      String channel,
      String etag,
      String tag,
      String latestVersion,
      String releaseUrl,
      String manifestJson,
      String manifestSig,
      Map<String, AssetRef> assets,
      String error,
      Instant rateLimitReset) {
    static final Cache EMPTY =
        new Cache(null, null, null, null, null, null, null, null, Map.of(), null, null);
  }

  /** The decision for this program and machine (3.3). */
  public record Offer(
      boolean available,
      ReleaseManifest manifest,
      ReleaseManifest.Asset asset,
      String reason,
      boolean tooOld,
      String releaseUrl) {
    static Offer none(String reason) {
      return new Offer(false, null, null, reason, false, null);
    }
  }

  private final Database db;
  private final AppVersion running;
  private final Program program;
  private final Platform platform;
  private final Function<Settings, GitHubReleases> clients;
  private final ManifestVerifier verifier;
  private final Clock clock;

  public UpdateChecker(
      Database db,
      AppVersion running,
      Program program,
      Platform platform,
      Function<Settings, GitHubReleases> clients,
      ManifestVerifier verifier,
      Clock clock) {
    this.db = db;
    this.running = running;
    this.program = program;
    this.platform = platform;
    this.clients = clients;
    this.verifier = verifier;
    this.clock = clock;
  }

  /**
   * The real thing: this build, this machine, api.github.com, the configured key ({@link
   * UpdateSource}, by default the one bundled with the build).
   */
  public static UpdateChecker standard(Database db, Program program) {
    AppVersion v = AppVersion.current();
    Platform p = Platform.current();
    String ua =
        "HomelabInv/"
            + v.version()
            + " ("
            + program.name().toLowerCase(java.util.Locale.ROOT)
            + "; "
            + p
            + ")";
    return new UpdateChecker(
        db,
        v,
        program,
        p,
        s ->
            new GitHubReleases(
                SafeHttp.github(s.token(), s.proxy(), ua), "https://api.github.com", s.repo()),
        UpdateSource.verifier(),
        Clock.systemUTC());
  }

  public AppVersion running() {
    return running;
  }

  public Platform platform() {
    return platform;
  }

  public Settings settings() {
    return db.jdbi().withHandle(UpdateChecker::settings);
  }

  static Settings settings(Handle h) {
    UpdateSource.Local local = UpdateSource.local();
    return new Settings(
        local.enabled().orElseGet(() -> SettingsService.getBool(h, "update.enabled", true)),
        local.repo().orElseGet(() -> SettingsService.getString(h, "update.repo", DEFAULT_REPO)),
        SettingsService.getString(h, "update.channel", "stable"),
        SettingsService.getString(h, "update.github_token", null),
        Integer.parseInt(SettingsService.getString(h, "update.check_hours", "6")),
        SettingsService.getString(h, "update.proxy", null));
  }

  public GitHubReleases client() {
    return clients.apply(settings());
  }

  public Cache cache() {
    return db.jdbi()
        .withHandle(
            h ->
                SettingsService.get(h, CACHE_KEY).map(UpdateChecker::fromJson).orElse(Cache.EMPTY));
  }

  /**
   * Returns the shared result, asking GitHub first when it is stale (or {@code force}), unless
   * updates are off or a rate limit is in force. {@code channelOverride} = a desktop's own channel.
   */
  public Cache check(boolean force, String channelOverride) {
    Settings s = settings();
    String channel = channelOverride != null ? channelOverride : s.channel();
    Cache c = cache();
    Instant now = clock.instant();
    if (!s.enabled()) {
      return c;
    }
    if (c.rateLimitReset() != null && now.isBefore(c.rateLimitReset())) {
      return c;
    }
    boolean fresh =
        c.checkedAt() != null
            && channel.equals(c.channel())
            && c.checkedAt().plus(Duration.ofHours(s.checkHours())).isAfter(now);
    if (fresh && !force) {
      return c;
    }
    Cache out;
    try {
      GitHubReleases gh = clients.apply(s);
      GitHubReleases.Fetch f = gh.latest(channel, channel.equals(c.channel()) ? c.etag() : null);
      if (f.rateLimitReset() != null && f.release() == null && !f.notModified()) {
        out = with(c, now, channel, c.etag(), "GitHub rate limit reached", f.rateLimitReset());
      } else if (f.notModified()) {
        out = with(c, now, channel, c.etag(), null, null);
      } else if (f.release() == null) {
        out =
            new Cache(
                now,
                channel,
                f.etag(),
                null,
                null,
                null,
                null,
                null,
                Map.of(),
                null,
                f.rateLimitReset());
      } else {
        out = fromRelease(gh, f, now, channel);
      }
    } catch (UpdateException e) {
      LOG.info("update check failed: {}", e.getMessage());
      out = with(c, now, channel, c.etag(), e.getMessage(), c.rateLimitReset());
    }
    store(out);
    return out;
  }

  private Cache fromRelease(
      GitHubReleases gh, GitHubReleases.Fetch f, Instant now, String channel) {
    GitHubReleases.Release r = f.release();
    GitHubReleases.Asset man = r.asset("update-manifest.json");
    GitHubReleases.Asset sig = r.asset("update-manifest.json.sig");
    if (man == null || sig == null) {
      LOG.warn("release {} has no manifest", r.tag());
      return new Cache(
          now,
          channel,
          f.etag(),
          r.tag(),
          null,
          r.htmlUrl(),
          null,
          null,
          Map.of(),
          "Release " + r.tag() + " has no update manifest",
          null);
    }
    byte[] mj = gh.small(man);
    byte[] ms = gh.small(sig);
    ReleaseManifest m;
    try {
      m = verifier.verified(mj, ms, r.tag());
    } catch (UpdateException e) {
      badSignature(r.tag(), e.getMessage());
      return new Cache(
          now,
          channel,
          null,
          r.tag(),
          null,
          r.htmlUrl(),
          null,
          null,
          Map.of(),
          e.getMessage(),
          null);
    }
    Map<String, AssetRef> refs = new LinkedHashMap<>();
    for (ReleaseManifest.Asset a : m.assets()) {
      GitHubReleases.Asset ga = r.asset(a.name());
      if (ga != null) {
        refs.put(a.name(), new AssetRef(ga.id(), ga.browserUrl(), ga.apiUrl()));
      }
    }
    return new Cache(
        now,
        channel,
        f.etag(),
        r.tag(),
        m.version(),
        r.htmlUrl(),
        new String(mj, StandardCharsets.UTF_8),
        new String(ms, StandardCharsets.US_ASCII),
        refs,
        null,
        null);
  }

  /** A specific release by tag, verified (not stored in the shared cache). */
  public Cache release(String tag) {
    Settings s = settings();
    GitHubReleases gh = clients.apply(s);
    GitHubReleases.Release r = gh.byTag(tag.startsWith("v") ? tag : "v" + tag);
    Cache c =
        fromRelease(
            gh, new GitHubReleases.Fetch(false, null, r, null), clock.instant(), s.channel());
    if (c.manifestJson() == null) {
      throw new UpdateException(c.error());
    }
    return c;
  }

  /** The verified manifest of any cache entry, or an exception saying why not. */
  public ReleaseManifest requireManifest(Cache c) {
    ReleaseManifest m = manifest(c);
    if (m == null) {
      throw new UpdateException(c.error() != null ? c.error() : "No release information yet");
    }
    return m;
  }

  public ManifestVerifier verifier() {
    return verifier;
  }

  void badSignature(String tag, String why) {
    db.useTransaction(
        h ->
            NotificationService.create(
                h,
                "update_bad_signature",
                "upd-sig:" + tag,
                "Release " + tag + " is not a valid signed release",
                why + ". It was ignored. If you didn't publish it, check the GitHub repository.",
                null,
                null));
  }

  static Cache with(
      Cache c, Instant now, String channel, String etag, String error, Instant reset) {
    return new Cache(
        now,
        channel,
        etag,
        c.tag(),
        c.latestVersion(),
        c.releaseUrl(),
        c.manifestJson(),
        c.manifestSig(),
        c.assets(),
        error,
        reset);
  }

  void store(Cache c) {
    String json = toJson(c).toString();
    db.useTransaction(
        h ->
            h.createUpdate(
                    "INSERT INTO settings (setting_key, value) VALUES (:k, CAST(:v AS JSON))"
                        + " ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
                .bind("k", CACHE_KEY)
                .bind("v", json)
                .execute());
  }

  static ObjectNode toJson(Cache c) {
    ObjectNode n = JSON.createObjectNode();
    n.put("checked_at", c.checkedAt() == null ? null : c.checkedAt().toString());
    n.put("channel", c.channel());
    n.put("etag", c.etag());
    n.put("tag", c.tag());
    n.put("latest_version", c.latestVersion());
    n.put("release_url", c.releaseUrl());
    n.put("manifest_json", c.manifestJson());
    n.put("manifest_sig", c.manifestSig());
    ObjectNode a = n.putObject("assets");
    c.assets()
        .forEach(
            (k, v) ->
                a.putObject(k)
                    .put("id", v.id())
                    .put("browser_url", v.browserUrl())
                    .put("api_url", v.apiUrl()));
    n.put("error", c.error());
    n.put("rate_limit_reset", c.rateLimitReset() == null ? null : c.rateLimitReset().toString());
    return n;
  }

  static Cache fromJson(JsonNode n) {
    Map<String, AssetRef> refs = new LinkedHashMap<>();
    for (var e : n.path("assets").properties()) {
      refs.put(
          e.getKey(),
          new AssetRef(
              e.getValue().path("id").asLong(),
              e.getValue().path("browser_url").asText(null),
              e.getValue().path("api_url").asText(null)));
    }
    return new Cache(
        instant(n.path("checked_at").asText(null)),
        n.path("channel").asText(null),
        n.path("etag").asText(null),
        n.path("tag").asText(null),
        n.path("latest_version").asText(null),
        n.path("release_url").asText(null),
        n.path("manifest_json").asText(null),
        n.path("manifest_sig").asText(null),
        refs,
        n.path("error").asText(null),
        instant(n.path("rate_limit_reset").asText(null)));
  }

  static Instant instant(String s) {
    return s == null || s.isEmpty() ? null : Instant.parse(s);
  }

  /** The verified manifest in the cache, or null (re-checked every time: the row is shared). */
  public ReleaseManifest manifest(Cache c) {
    if (c.manifestJson() == null || c.manifestSig() == null) {
      return null;
    }
    return verifier.verified(
        c.manifestJson().getBytes(StandardCharsets.UTF_8),
        c.manifestSig().getBytes(StandardCharsets.US_ASCII),
        c.tag());
  }

  /** Decision rules 1–4 of 3.3 (rule 5, the install layout, is the caller's). */
  public Offer offer(Cache c, Set<String> skipped) {
    if (running.isDev()) {
      return Offer.none("Development build: no self-update");
    }
    ReleaseManifest m;
    try {
      m = manifest(c);
    } catch (UpdateException e) {
      return Offer.none(e.getMessage());
    }
    if (m == null) {
      return Offer.none(c.error() != null ? c.error() : "Up to date");
    }
    Semver now = running.semver();
    Semver latest = AppVersion.parseVersion(m.version());
    if (now == null || latest == null || !latest.isGreaterThan(now)) {
      return Offer.none("Up to date");
    }
    Semver min = AppVersion.parseVersion(m.minUpdateFrom());
    if (min != null && now.isLowerThan(min)) {
      return new Offer(
          false,
          m,
          null,
          "Too old to update directly. Download the installer for " + m.version(),
          true,
          c.releaseUrl());
    }
    var asset = program == Program.DESKTOP ? m.desktopImage(platform) : m.cliJar();
    if (asset.isEmpty()) {
      return new Offer(
          false,
          m,
          null,
          "No "
              + (program == Program.DESKTOP ? platform + " build" : "CLI jar")
              + " in release "
              + m.version(),
          false,
          c.releaseUrl());
    }
    if (skipped != null && skipped.contains(m.version()) && !m.critical()) {
      return new Offer(false, m, asset.get(), "Skipped by you", false, c.releaseUrl());
    }
    return new Offer(true, m, asset.get(), null, false, c.releaseUrl());
  }

  /** Downloads an offered asset into {@code dir} (verified against the manifest). */
  public Path download(Cache c, ReleaseManifest.Asset a, Path dir, Downloader.Progress p) {
    AssetRef ref = c.assets().get(a.name());
    if (ref == null) {
      throw new UpdateException(a.name() + " is not attached to the release");
    }
    GitHubReleases gh = client();
    GitHubReleases.Asset ga =
        new GitHubReleases.Asset(ref.id(), a.name(), a.size(), ref.browserUrl(), ref.apiUrl());
    return new Downloader(gh.http()).fetch(gh.assetUri(ga), gh.assetHeaders(ga), a, dir, p);
  }
}
