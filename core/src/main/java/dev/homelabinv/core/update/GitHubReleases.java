package dev.homelabinv.core.update;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.semver4j.Semver;

/** GitHub Releases API calls (SPEC-UPDATE 3.2): ETag, channels, rate limit, private repos. */
public final class GitHubReleases {
  static final long API_MAX = 2L * 1024 * 1024;
  static final ObjectMapper JSON = new ObjectMapper();

  /** One release asset. {@code apiUrl} is used with a token (private repo). */
  public record Asset(long id, String name, long size, String browserUrl, String apiUrl) {}

  public record Release(
      String tag, boolean prerelease, boolean draft, String htmlUrl, List<Asset> assets) {
    public Asset asset(String name) {
      return assets.stream().filter(a -> a.name().equals(name)).findFirst().orElse(null);
    }
  }

  /** Result of one check: 304 = {@code notModified}; {@code rateLimitReset} set when limited. */
  public record Fetch(boolean notModified, String etag, Release release, Instant rateLimitReset) {}

  private final SafeHttp http;
  private final String apiBase;
  private final String repo;

  public GitHubReleases(SafeHttp http, String apiBase, String repo) {
    if (!repo.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
      throw new UpdateException("update.repo must look like owner/name");
    }
    this.http = http;
    this.apiBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
    this.repo = repo;
  }

  Map<String, String> apiHeaders(String etag) {
    Map<String, String> h = new LinkedHashMap<>();
    h.put("Accept", "application/vnd.github+json");
    h.put("X-GitHub-Api-Version", "2022-11-28");
    if (etag != null && !etag.isBlank()) {
      h.put("If-None-Match", etag);
    }
    return h;
  }

  /** Latest release for the channel ({@code stable} or {@code beta}). */
  public Fetch latest(String channel, String etag) {
    boolean beta = "beta".equals(channel);
    URI u =
        URI.create(
            apiBase + "/repos/" + repo + (beta ? "/releases?per_page=10" : "/releases/latest"));
    SafeHttp.Response r = http.get(u, apiHeaders(etag), API_MAX);
    Instant reset = rateLimit(r);
    if (r.status() == 304) {
      return new Fetch(true, etag, null, null);
    }
    if (reset != null && (r.status() == 403 || r.status() == 429 || r.status() == 200)) {
      if (r.status() != 200) {
        return new Fetch(false, etag, null, reset);
      }
    }
    if (r.status() == 404) {
      throw new UpdateException(
          beta
              ? "No releases found (a private repository needs update.github_token)"
              : "No published release (a private repository needs update.github_token)");
    }
    if (r.status() != 200) {
      throw new UpdateException("GitHub answered " + r.status());
    }
    String newEtag = r.header("ETag").orElse(null);
    JsonNode n;
    try {
      n = JSON.readTree(r.body());
    } catch (IOException e) {
      throw new UpdateException("GitHub sent invalid JSON");
    }
    Release rel;
    if (beta) {
      rel = null;
      Semver best = null;
      for (JsonNode x : n) {
        Release c = release(x);
        Semver v = AppVersion.parseVersion(c.tag());
        if (c.draft() || v == null) {
          continue;
        }
        if (best == null || v.isGreaterThan(best)) {
          best = v;
          rel = c;
        }
      }
    } else {
      rel = release(n);
      if (rel.draft() || rel.prerelease()) {
        rel = null;
      }
    }
    return new Fetch(false, newEtag, rel, reset);
  }

  /** One release by tag ({@code inv update apply --version 1.4.2}). */
  public Release byTag(String tag) {
    URI u = URI.create(apiBase + "/repos/" + repo + "/releases/tags/" + tag);
    SafeHttp.Response r = http.get(u, apiHeaders(null), API_MAX);
    if (r.status() == 404) {
      throw new UpdateException("No release " + tag);
    }
    if (r.status() != 200) {
      throw new UpdateException("GitHub answered " + r.status());
    }
    try {
      return release(JSON.readTree(r.body()));
    } catch (IOException e) {
      throw new UpdateException("GitHub sent invalid JSON");
    }
  }

  static Instant rateLimit(SafeHttp.Response r) {
    boolean limited =
        r.status() == 429
            || (r.status() == 403 && r.header("X-RateLimit-Remaining").orElse("1").equals("0"))
            || r.header("X-RateLimit-Remaining").map("0"::equals).orElse(false);
    if (!limited) {
      return null;
    }
    return r.header("X-RateLimit-Reset")
        .map(s -> Instant.ofEpochSecond(Long.parseLong(s.trim())))
        .orElse(Instant.now().plusSeconds(3600));
  }

  static Release release(JsonNode x) {
    List<Asset> assets = new ArrayList<>();
    for (JsonNode a : x.path("assets")) {
      assets.add(
          new Asset(
              a.path("id").asLong(),
              a.path("name").asText(),
              a.path("size").asLong(),
              a.path("browser_download_url").asText(null),
              a.path("url").asText(null)));
    }
    return new Release(
        x.path("tag_name").asText(),
        x.path("prerelease").asBoolean(),
        x.path("draft").asBoolean(),
        x.path("html_url").asText(null),
        assets);
  }

  /** The URL and headers to download an asset: API URL with a token, else the browser URL. */
  public URI assetUri(Asset a) {
    return URI.create(http.hasToken() && a.apiUrl() != null ? a.apiUrl() : a.browserUrl());
  }

  public Map<String, String> assetHeaders(Asset a) {
    Map<String, String> h = new LinkedHashMap<>();
    h.put("Accept", "application/octet-stream");
    return h;
  }

  /** Small asset (manifest, signature) into memory. */
  public byte[] small(Asset a) {
    SafeHttp.Response r = http.get(assetUri(a), assetHeaders(a), API_MAX);
    if (r.status() != 200) {
      throw new UpdateException("Download of " + a.name() + " failed: HTTP " + r.status());
    }
    return r.body();
  }

  public SafeHttp http() {
    return http;
  }
}
