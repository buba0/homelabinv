package dev.homelabinv.core.update;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** A local HTTPS server standing in for GitHub, with a self-signed cert the client trusts. */
final class FakeGitHub implements AutoCloseable {
  static final String PW = "changeit";
  final HttpsServer server;
  final SSLContext clientSsl;
  final Map<String, HttpHandler> routes = new ConcurrentHashMap<>();
  final List<String> log = new CopyOnWriteArrayList<>();
  final List<String> authSeen = new CopyOnWriteArrayList<>();

  FakeGitHub(Path dir) throws Exception {
    Path ks = dir.resolve("ks.p12");
    if (!Files.exists(ks)) {
      Process p =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                  "-genkeypair",
                  "-alias",
                  "t",
                  "-keyalg",
                  "EC",
                  "-groupname",
                  "secp256r1",
                  "-dname",
                  "CN=localhost",
                  "-ext",
                  "SAN=dns:localhost,ip:127.0.0.1",
                  "-validity",
                  "2",
                  "-keystore",
                  ks.toString(),
                  "-storepass",
                  PW,
                  "-storetype",
                  "PKCS12")
              .redirectErrorStream(true)
              .start();
      String out = new String(p.getInputStream().readAllBytes());
      if (p.waitFor() != 0) {
        throw new IllegalStateException("keytool: " + out);
      }
    }
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (FileInputStream in = new FileInputStream(ks.toFile())) {
      store.load(in, PW.toCharArray());
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(store, PW.toCharArray());
    SSLContext serverSsl = SSLContext.getInstance("TLS");
    serverSsl.init(kmf.getKeyManagers(), null, null);
    TrustManagerFactory tmf =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(store);
    clientSsl = SSLContext.getInstance("TLS");
    clientSsl.init(null, tmf.getTrustManagers(), null);
    server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(serverSsl));
    server.createContext(
        "/",
        ex -> {
          String path = ex.getRequestURI().toString();
          log.add(ex.getRequestMethod() + " " + ex.getRequestHeaders().getFirst("Host") + path);
          String auth = ex.getRequestHeaders().getFirst("Authorization");
          if (auth != null) {
            authSeen.add(ex.getRequestHeaders().getFirst("Host") + path);
          }
          HttpHandler h = routes.get(ex.getRequestURI().getPath());
          if (h == null) {
            send(ex, 404, new byte[0], Map.of());
          } else {
            h.handle(ex);
          }
        });
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  /** https://localhost:port */
  String base() {
    return "https://localhost:" + port();
  }

  /** The other allowed name for the same server (an "asset host"). */
  String otherBase() {
    return "https://127.0.0.1:" + port();
  }

  SafeHttp http(String token) {
    return new SafeHttp(
        Set.of("localhost", "127.0.0.1"), "localhost", clientSsl, null, token, "test");
  }

  static void send(HttpExchange ex, int status, byte[] body, Map<String, String> headers)
      throws IOException {
    headers.forEach((k, v) -> ex.getResponseHeaders().add(k, v));
    ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      ex.getResponseBody().write(body);
    }
    ex.close();
  }

  @Override
  public void close() {
    server.stop(0);
  }

  // ---- signing helpers ----

  static KeyPair keyPair() throws Exception {
    return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
  }

  static byte[] sign(PrivateKey k, byte[] data) throws Exception {
    Signature s = Signature.getInstance("Ed25519");
    s.initSign(k);
    s.update(data);
    return Base64.getEncoder().encode(s.sign());
  }
}
