package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.update.ManifestSigner;
import dev.homelabinv.core.update.ManifestVerifier;
import dev.homelabinv.core.update.ReleaseManifest;
import dev.homelabinv.core.update.UpdateException;
import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv release sign}: signs a release's update manifest offline (RELEASE-PREP 6.2 option A,
 * docs/updating.md). Needs no database and no config.
 */
@Command(
    name = "release",
    mixinStandardHelpOptions = true,
    description = "Release tools for maintainers.",
    subcommands = {ReleaseCommand.Sign.class})
public final class ReleaseCommand {
  @ParentCommand Inv root;

  @Command(
      name = "sign",
      description = {
        "Sign update-manifest.json with your Ed25519 private key and write <manifest>.sig.",
        "The signature is checked against the public key built into this inv (or --public-key)"
            + " before the file is written."
      })
  static final class Sign implements Callable<Integer> {
    @ParentCommand ReleaseCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", paramLabel = "MANIFEST", description = "The release's manifest.")
    Path manifest;

    @Option(
        names = {"-k", "--key"},
        required = true,
        paramLabel = "FILE",
        description = "Ed25519 private key, PKCS#8 PEM (openssl genpkey -algorithm ed25519).")
    Path keyFile;

    @Option(
        names = "--public-key",
        paramLabel = "FILE",
        description =
            "Public key PEM to verify with, instead of the one built into this inv (forks).")
    Path publicKey;

    @Option(
        names = {"-o", "--out"},
        paramLabel = "FILE",
        description = "Where to write the signature (default: MANIFEST.sig).")
    Path out;

    @Option(
        names = "--passphrase-stdin",
        description = "Read the passphrase of an encrypted key from standard input.")
    boolean passphraseStdin;

    @Override
    public Integer call() {
      PrintWriter o = spec.commandLine().getOut();
      PrintWriter err = spec.commandLine().getErr();
      char[] pass = null;
      try {
        byte[] bytes = Files.readAllBytes(manifest);
        ReleaseManifest m = ReleaseManifest.parse(bytes);
        String pem = Files.readString(keyFile, StandardCharsets.US_ASCII);
        if (ManifestSigner.isEncrypted(pem)) {
          pass = passphrase();
        }
        ManifestSigner signer = new ManifestSigner(ManifestSigner.readPrivateKey(pem, pass));
        byte[] sig = signer.signatureFile(bytes);
        ManifestVerifier verifier =
            publicKey != null
                ? new ManifestVerifier(ManifestVerifier.parsePem(Files.readString(publicKey)))
                : ManifestVerifier.bundled();
        if (!verifier.verify(bytes, sig)) {
          err.println(
              spec.commandLine()
                  .getColorScheme()
                  .errorText(
                      "error: the key doesn't match "
                          + (publicKey != null
                              ? "the public key " + publicKey
                              : "the public key built into this inv")
                          + "; nothing written"));
          return Inv.VALIDATION;
        }
        Path target = out != null ? out : manifest.resolveSibling(manifest.getFileName() + ".sig");
        Path dir = target.toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(dir != null ? dir : Path.of("."), ".sig-", ".tmp");
        Files.write(tmp, sig);
        Files.move(
            tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        o.println("Signed HomelabInv " + m.version() + ": " + target);
        o.println("Upload it to the draft release next to " + manifest.getFileName() + ".");
        o.flush();
        return Inv.OK;
      } catch (NoSuchFileException e) {
        err.println(
            spec.commandLine().getColorScheme().errorText("error: no such file: " + e.getFile()));
        return Inv.NOT_FOUND;
      } catch (UpdateException e) {
        err.println(spec.commandLine().getColorScheme().errorText("error: " + e.getMessage()));
        return Inv.VALIDATION;
      } catch (IOException e) {
        err.println(spec.commandLine().getColorScheme().errorText("error: " + e.getMessage()));
        return Inv.UNEXPECTED;
      } finally {
        if (pass != null) {
          Arrays.fill(pass, '\0');
        }
      }
    }

    private char[] passphrase() throws IOException {
      if (passphraseStdin) {
        BufferedReader r =
            new BufferedReader(new InputStreamReader(parent.root.stdin(), StandardCharsets.UTF_8));
        String line = r.readLine();
        return line == null ? new char[0] : line.toCharArray();
      }
      Console c = System.console();
      if (c == null) {
        throw new UpdateException(
            "The key is encrypted: run at a terminal or use --passphrase-stdin");
      }
      char[] p = c.readPassword("Passphrase for %s: ", keyFile.getFileName());
      return p == null ? new char[0] : p;
    }
  }
}
