package dev.homelabinv.core.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.net.ssl.SSLContext;

/**
 * The updater's only way out to the network (SPEC-UPDATE 7.2): HTTPS only, redirects followed by
 * this code (max 5 hops, allowed hosts only), the token sent only to the API host, body caps.
 */
public final class SafeHttp {
  public static final Set<String> GITHUB_HOSTS =
      Set.of(
          "api.github.com",
          "github.com",
          "objects.githubusercontent.com",
          "release-assets.githubusercontent.com");
  public static final String API_HOST = "api.github.com";
  static final int MAX_REDIRECTS = 5;

  /** Status, headers and (capped) body of a response. */
  public record Response(int status, Map<String, List<String>> headers, byte[] body) {
    public Optional<String> header(String name) {
      for (var e : headers.entrySet()) {
        if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
          return Optional.of(e.getValue().get(0));
        }
      }
      return Optional.empty();
    }
  }

  private final HttpClient client;
  private final Set<String> allowedHosts;
  private final String authHost;
  private final String token;
  private final String userAgent;

  /**
   * Production client for GitHub; {@code proxy} like {@code http://proxy.example.lan:3128} or null.
   */
  public static SafeHttp github(String token, String proxy, String userAgent) {
    return new SafeHttp(GITHUB_HOSTS, API_HOST, null, proxy, token, userAgent);
  }

  /** For tests: another host list and a trust store. */
  public SafeHttp(
      Set<String> allowedHosts,
      String authHost,
      SSLContext ssl,
      String proxy,
      String token,
      String userAgent) {
    HttpClient.Builder b =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER);
    if (ssl != null) {
      b.sslContext(ssl);
    }
    if (proxy != null && !proxy.isBlank()) {
      URI p = URI.create(proxy);
      b.proxy(ProxySelector.of(new InetSocketAddress(p.getHost(), p.getPort())));
    } else if (ProxySelector.getDefault() != null) {
      b.proxy(ProxySelector.getDefault());
    }
    this.client = b.build();
    this.allowedHosts = Set.copyOf(allowedHosts);
    this.authHost = authHost;
    this.token = token == null || token.isBlank() ? null : token;
    this.userAgent = userAgent;
  }

  public boolean hasToken() {
    return token != null;
  }

  void check(URI u) {
    if (!"https".equalsIgnoreCase(u.getScheme())) {
      throw new UpdateException("Refusing a non-HTTPS URL: " + u);
    }
    String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
    if (!allowedHosts.contains(host)) {
      throw new UpdateException("Refusing to contact " + host + " (not a GitHub host)");
    }
  }

  private HttpRequest.Builder request(URI u, Map<String, String> headers) {
    HttpRequest.Builder r =
        HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(30)).header("User-Agent", userAgent);
    headers.forEach(r::header);
    if (token != null && u.getHost().equalsIgnoreCase(authHost)) {
      r.header("Authorization", "Bearer " + token);
    }
    return r.GET();
  }

  /** GET with the body capped at {@code maxBytes} (7.2: API bodies at 2 MB). */
  public Response get(URI uri, Map<String, String> headers, long maxBytes) {
    return send(
        uri,
        headers,
        (status, in) -> {
          byte[] buf = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
          if (buf.length > maxBytes) {
            throw new UpdateException("Response from GitHub is larger than " + maxBytes + " bytes");
          }
          return buf;
        });
  }

  /**
   * Streams a download into {@code out}, feeding {@code md}; cut off past {@code maxBytes}. Returns
   * the final response (body empty) so the caller can see 200 vs 206.
   */
  public Response download(
      URI uri, Map<String, String> headers, OutputStream out, MessageDigest md, long maxBytes) {
    return send(
        uri,
        headers,
        (status, in) -> {
          if (status != 200 && status != 206) {
            in.readNBytes(64 * 1024);
            return new byte[0];
          }
          byte[] buf = new byte[64 * 1024];
          long total = 0;
          int n;
          while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) {
              throw new UpdateException("Download is larger than the manifest says; cut off");
            }
            out.write(buf, 0, n);
            if (md != null) {
              md.update(buf, 0, n);
            }
          }
          return new byte[0];
        });
  }

  interface Body {
    byte[] read(int status, InputStream in) throws IOException;
  }

  private Response send(URI start, Map<String, String> headers, Body body) {
    URI u = start;
    for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
      check(u);
      HttpResponse<InputStream> r;
      try {
        r = client.send(request(u, headers).build(), HttpResponse.BodyHandlers.ofInputStream());
      } catch (IOException e) {
        throw new UpdateException("Couldn't reach " + u.getHost() + ": " + e.getMessage(), e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UpdateException("Interrupted", e);
      }
      int s = r.statusCode();
      if (s == 301 || s == 302 || s == 303 || s == 307 || s == 308) {
        String loc = r.headers().firstValue("Location").orElse(null);
        try (InputStream in = r.body()) {
          in.readNBytes(8192);
        } catch (IOException e) {
          // ignore the redirect body
        }
        if (loc == null) {
          throw new UpdateException("Redirect without a Location from " + u.getHost());
        }
        u = u.resolve(loc);
        continue;
      }
      try (InputStream in = r.body()) {
        return new Response(s, r.headers().map(), body.read(s, in));
      } catch (IOException e) {
        throw new UpdateException(
            "Download from " + u.getHost() + " broke off: " + e.getMessage(), e);
      }
    }
    throw new UpdateException("Too many redirects");
  }
}
