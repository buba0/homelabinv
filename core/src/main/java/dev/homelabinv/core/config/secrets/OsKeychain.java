package dev.homelabinv.core.config.secrets;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * The OS keychain through the tools every desktop already has, no native library (DECISIONS
 * 2026-12-17):
 *
 * <ul>
 *   <li>macOS: {@code security} (login keychain); writes go through {@code security -i} on stdin
 *       with the password hex-encoded, so it never appears in an argument list.
 *   <li>Linux: {@code secret-tool} (libsecret / Secret Service: GNOME Keyring, KWallet); it reads
 *       the password from stdin.
 *   <li>Windows: Credential Manager via PowerShell calling {@code CredWrite}/{@code CredRead}; the
 *       script is the argument, the password goes through stdin as base64.
 * </ul>
 *
 * Each entry is named {@code <key>@<scope>}, where scope is a short hash of the config file's path,
 * so two config files (two databases) don't overwrite each other's password.
 */
public final class OsKeychain implements SecretStore {
  public static final String SERVICE = "HomelabInv";

  /** Which tool to use. */
  public enum Kind {
    MACOS,
    LINUX,
    WINDOWS
  }

  private final Kind kind;
  private final String scope;
  private final CommandRunner runner;

  public OsKeychain(Kind kind, String scope, CommandRunner runner) {
    this.kind = kind;
    this.scope = scope;
    this.runner = runner;
  }

  public Kind kind() {
    return kind;
  }

  String account(String key) {
    return key + "@" + scope;
  }

  @Override
  public String describe() {
    return switch (kind) {
      case MACOS -> "macOS Keychain";
      case LINUX -> "Secret Service (secret-tool)";
      case WINDOWS -> "Windows Credential Manager";
    };
  }

  @Override
  public Optional<String> get(String key) {
    CommandRunner.Result r = runner.run(readCommand(key), stdinForRead());
    if (r.exitCode() != 0) {
      return Optional.empty(); // not stored (or keychain locked/cancelled)
    }
    String out = r.stdout();
    if (kind == Kind.WINDOWS) {
      String b64 = out.strip();
      if (b64.isEmpty()) {
        return Optional.empty();
      }
      out = new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
    } else if (out.endsWith("\n")) { // security always, secret-tool on a tty
      out = out.substring(0, out.length() - 1);
    }
    return out.isEmpty() ? Optional.empty() : Optional.of(out);
  }

  @Override
  public void put(String key, String value) {
    CommandRunner.Result r = runner.run(writeCommand(key), stdinForWrite(key, value));
    if (r.exitCode() != 0) {
      throw new SecretStoreException(describe() + " refused to store the password");
    }
  }

  @Override
  public void delete(String key) {
    runner.run(deleteCommand(key), kind == Kind.WINDOWS ? "" : null);
  }

  List<String> readCommand(String key) {
    return switch (kind) {
      case MACOS ->
          List.of("security", "find-generic-password", "-s", SERVICE, "-a", account(key), "-w");
      case LINUX ->
          List.of("secret-tool", "lookup", "application", "homelabinv", "account", account(key));
      case WINDOWS -> powershell(WIN_READ.replace("@TARGET@", target(key)));
    };
  }

  List<String> writeCommand(String key) {
    return switch (kind) {
      case MACOS -> List.of("security", "-i");
      case LINUX ->
          List.of(
              "secret-tool",
              "store",
              "--label=" + SERVICE + " " + key,
              "application",
              "homelabinv",
              "account",
              account(key));
      case WINDOWS -> powershell(WIN_WRITE.replace("@TARGET@", target(key)));
    };
  }

  List<String> deleteCommand(String key) {
    return switch (kind) {
      case MACOS ->
          List.of("security", "delete-generic-password", "-s", SERVICE, "-a", account(key));
      case LINUX ->
          List.of("secret-tool", "clear", "application", "homelabinv", "account", account(key));
      case WINDOWS -> powershell(WIN_DELETE.replace("@TARGET@", target(key)));
    };
  }

  private String stdinForRead() {
    return kind == Kind.WINDOWS ? "" : null;
  }

  String stdinForWrite(String key, String value) {
    byte[] b = value.getBytes(StandardCharsets.UTF_8);
    return switch (kind) {
      // account() is [A-Za-z0-9._@-] only, so it needs no quoting in security's own parser
      case MACOS ->
          "add-generic-password -U -s "
              + SERVICE
              + " -a "
              + account(key)
              + " -X "
              + HexFormat.of().formatHex(b)
              + "\n";
      case LINUX -> value;
      case WINDOWS -> Base64.getEncoder().encodeToString(b) + "\n";
    };
  }

  private String target(String key) {
    return SERVICE + ":" + account(key);
  }

  private static List<String> powershell(String script) {
    String encoded =
        Base64.getEncoder().encodeToString((WIN_TYPE + script).getBytes(StandardCharsets.UTF_16LE));
    return List.of(
        "powershell.exe",
        "-NoProfile",
        "-NonInteractive",
        "-ExecutionPolicy",
        "Bypass",
        "-EncodedCommand",
        encoded);
  }

  private static final String WIN_TYPE =
      """
      $ErrorActionPreference = 'Stop'
      if (-not ('HlCred' -as [type])) {
      Add-Type -TypeDefinition @'
      using System;
      using System.Runtime.InteropServices;
      public static class HlCred {
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        public struct CREDENTIAL {
          public int Flags; public int Type; public string TargetName; public string Comment;
          public System.Runtime.InteropServices.ComTypes.FILETIME LastWritten;
          public int CredentialBlobSize; public IntPtr CredentialBlob; public int Persist;
          public int AttributeCount; public IntPtr Attributes; public string TargetAlias;
          public string UserName;
        }
        [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool CredWrite(ref CREDENTIAL c, int flags);
        [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool CredRead(string target, int type, int flags, out IntPtr c);
        [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool CredDelete(string target, int type, int flags);
        [DllImport("advapi32.dll")]
        static extern void CredFree(IntPtr p);
        public static void Write(string t, byte[] b) {
          CREDENTIAL c = new CREDENTIAL();
          c.Type = 1; c.TargetName = t; c.UserName = "HomelabInv"; c.Persist = 2;
          c.CredentialBlobSize = b.Length; c.CredentialBlob = Marshal.AllocHGlobal(b.Length);
          try {
            Marshal.Copy(b, 0, c.CredentialBlob, b.Length);
            if (!CredWrite(ref c, 0)) throw new System.ComponentModel.Win32Exception();
          } finally { Marshal.FreeHGlobal(c.CredentialBlob); }
        }
        public static byte[] Read(string t) {
          IntPtr p;
          if (!CredRead(t, 1, 0, out p)) return null;
          try {
            CREDENTIAL c = (CREDENTIAL) Marshal.PtrToStructure(p, typeof(CREDENTIAL));
            byte[] b = new byte[c.CredentialBlobSize];
            Marshal.Copy(c.CredentialBlob, b, 0, b.Length);
            return b;
          } finally { CredFree(p); }
        }
        public static void Delete(string t) { CredDelete(t, 1, 0); }
      }
      '@
      }
      """;

  private static final String WIN_READ =
      """
      $b = [HlCred]::Read('@TARGET@')
      if ($b -eq $null) { exit 3 }
      [Console]::Out.Write([Convert]::ToBase64String($b))
      """;

  private static final String WIN_WRITE =
      """
      $s = [Console]::In.ReadLine()
      [HlCred]::Write('@TARGET@', [Convert]::FromBase64String($s))
      """;

  private static final String WIN_DELETE =
      """
      [HlCred]::Delete('@TARGET@')
      """;
}
