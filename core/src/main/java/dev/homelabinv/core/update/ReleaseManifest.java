package dev.homelabinv.core.update;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The signed per-release manifest (SPEC-UPDATE 2.3). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReleaseManifest(
    int format,
    String version,
    String channel,
    @JsonProperty("released_at") Instant releasedAt,
    @JsonProperty("schema_version") int schemaVersion,
    @JsonProperty("min_schema_version") int minSchemaVersion,
    @JsonProperty("min_update_from") String minUpdateFrom,
    boolean critical,
    @JsonProperty("agent_auto_update") boolean agentAutoUpdate,
    @JsonProperty("notes_markdown") String notesMarkdown,
    List<Asset> assets) {

  public static final int FORMAT = 1;

  /** One downloadable file. {@code kind}: desktop_image, cli_jar, installer. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Asset(String name, String kind, String os, String arch, long size, String sha256) {}

  static final ObjectMapper JSON =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  /** Parses and checks the format; throws {@link UpdateException} on anything unexpected. */
  public static ReleaseManifest parse(byte[] json) {
    ReleaseManifest m;
    try {
      m = JSON.readValue(json, ReleaseManifest.class);
    } catch (IOException e) {
      throw new UpdateException("Manifest is not valid JSON: " + e.getMessage());
    }
    if (m.format() != FORMAT) {
      throw new UpdateException("Unknown manifest format " + m.format());
    }
    if (m.version() == null || AppVersion.parseVersion(m.version()) == null) {
      throw new UpdateException("Manifest has no valid version");
    }
    if (m.assets() == null) {
      throw new UpdateException("Manifest lists no assets");
    }
    for (Asset a : m.assets()) {
      if (a.name() == null
          || a.name().contains("/")
          || a.name().contains("\\")
          || a.sha256() == null
          || !a.sha256().matches("[0-9a-f]{64}")
          || a.size() <= 0) {
        throw new UpdateException("Manifest asset entry is invalid: " + a.name());
      }
    }
    return m;
  }

  /** The desktop app-image for a platform. */
  public Optional<Asset> desktopImage(Platform p) {
    return assets.stream()
        .filter(a -> "desktop_image".equals(a.kind()))
        .filter(a -> p.os().equals(a.os()) && p.arch().equals(a.arch()))
        .findFirst();
  }

  public Optional<Asset> cliJar() {
    return assets.stream().filter(a -> "cli_jar".equals(a.kind())).findFirst();
  }

  public Optional<Asset> byName(String name) {
    return assets.stream().filter(a -> a.name().equals(name)).findFirst();
  }
}
