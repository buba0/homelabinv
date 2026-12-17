package dev.homelabinv.core.config.secrets;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a keychain helper program. Secrets travel through stdin and stdout only, never through the
 * argument list (which other local users can see in {@code ps}).
 */
public interface CommandRunner {
  /** Exit code plus stdout of one run. */
  record Result(int exitCode, String stdout) {
    @Override
    public String toString() {
      return "Result[exit=" + exitCode + "]"; // stdout may hold a secret
    }
  }

  Result run(List<String> command, String stdin);

  /** The real thing: {@link ProcessBuilder}, 15 s timeout, stderr discarded. */
  CommandRunner SYSTEM =
      (command, stdin) -> {
        try {
          Process p =
              new ProcessBuilder(command)
                  .redirectError(ProcessBuilder.Redirect.DISCARD)
                  .redirectInput(ProcessBuilder.Redirect.PIPE)
                  .start();
          try (OutputStream in = p.getOutputStream()) {
            if (stdin != null) {
              in.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
          }
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          try (InputStream o = p.getInputStream()) {
            o.transferTo(out);
          }
          if (!p.waitFor(15, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new SecretStoreException(command.get(0) + " did not finish in 15 s");
          }
          return new Result(p.exitValue(), out.toString(StandardCharsets.UTF_8));
        } catch (IOException e) {
          throw new SecretStoreException("Cannot run " + command.get(0) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new SecretStoreException("Interrupted while running " + command.get(0), e);
        }
      };
}
