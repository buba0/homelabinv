package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SchemaVersionTest {
  private static final Pattern NAME = Pattern.compile("V(\\d+)__\\w+\\.(sql|java)");

  @Test
  void expectedVersionIsHighestMigration() throws Exception {
    // the source folder: with test fixtures, resources come from the jar on the classpath
    Path dir = Path.of("src/main/resources/db/migration");
    Path java = Path.of("src/main/java/db/migration"); // Java migrations (FIXES F-04)
    int max;
    try (Stream<Path> files =
        Stream.concat(Files.list(dir), Files.isDirectory(java) ? Files.list(java) : Stream.of())) {
      max =
          files
              .map(p -> NAME.matcher(p.getFileName().toString()))
              .filter(Matcher::matches)
              .mapToInt(m -> Integer.parseInt(m.group(1)))
              .max()
              .orElse(0);
    }
    assertThat(Schema.EXPECTED_VERSION).isEqualTo(max);
  }

  @Test
  void schemaStateKinds() {
    assertThat(new SchemaState(0, 2).kind()).isEqualTo(SchemaState.Kind.EMPTY);
    assertThat(new SchemaState(1, 2).kind()).isEqualTo(SchemaState.Kind.OLDER);
    assertThat(new SchemaState(2, 2).writable()).isTrue();
    assertThat(new SchemaState(3, 2).kind()).isEqualTo(SchemaState.Kind.NEWER);
    assertThat(new SchemaState(3, 2).writable()).isFalse();
  }
}
