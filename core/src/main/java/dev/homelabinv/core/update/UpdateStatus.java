package dev.homelabinv.core.update;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * {@code update-status.json}, the hand-off between the updater, the swap script / launcher guard
 * and the new version (SPEC-UPDATE 4.3, 4.4, 5.3, 5.4).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UpdateStatus(
    String phase,
    String from,
    String to,
    Integer attempts,
    @JsonProperty("ready_at") String readyAt,
    String reason) {
  public static final String FILE = "update-status.json";
  static final ObjectMapper JSON = new ObjectMapper();

  public static Optional<UpdateStatus> read(Path dir) {
    Path f = dir.resolve(FILE);
    if (!Files.isRegularFile(f)) {
      return Optional.empty();
    }
    try {
      return Optional.of(JSON.readValue(f.toFile(), UpdateStatus.class));
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  public void write(Path dir) {
    try {
      JarInstaller.writeAtomic(dir.resolve(FILE), JSON.writeValueAsString(this) + "\n");
    } catch (IOException e) {
      throw new UpdateException("Can't write " + FILE + ": " + e.getMessage(), e);
    }
  }

  public UpdateStatus withPhase(String p) {
    return new UpdateStatus(p, from, to, attempts, readyAt, reason);
  }
}
