package dev.homelabinv.core.notify;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.util.Json;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.jdbi.v3.core.Handle;

/**
 * Outgoing notification channels (SPEC 13.1): ntfy, email (Jakarta Mail), Discord. Configs live in
 * the settings {@code notify.ntfy}, {@code notify.email}, {@code notify.discord}; {@code
 * notify.matrix} switches event × channel (missing = on). A config with {@code "enabled": false}
 * keeps its fields but sends nothing (the Settings window's On switch, issue #1).
 */
public final class Channels {
  public static final List<String> ALL = List.of("ntfy", "email", "discord");
  public static final List<String> KINDS =
      List.of(
          "warranty_expiring",
          "maintenance_due",
          "maintenance_overdue",
          "loan_overdue",
          "low_stock",
          "rma_stale",
          "agent_offline",
          "print_failed",
          "labels_stale",
          "labels_low",
          "labels_batch_failed",
          "labels_not_printed",
          "view_not_empty",
          "digest");

  static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private Channels() {}

  /** One message to send. */
  public record Message(String kind, String title, String body) {}

  /** The channel's config when it is set up and switched on. */
  public static Optional<JsonNode> config(Handle h, String channel) {
    return SettingsService.get(h, "notify." + channel).filter(Channels::isOn);
  }

  /** True for a set-up channel config that isn't switched off ({@code "enabled": false}). */
  public static boolean isOn(JsonNode cfg) {
    if (cfg == null || !cfg.isObject()) {
      return false;
    }
    JsonNode en = cfg.get("enabled");
    boolean hasFields = cfg.size() > (en == null ? 0 : 1);
    return hasFields && (en == null || en.isNull() || en.asBoolean(true));
  }

  /** Whether {@code notify.matrix} sends this kind by this channel (missing = on). */
  public static boolean matrixOn(JsonNode matrix, String kind, String channel) {
    JsonNode row = matrix == null || !matrix.isObject() ? null : matrix.get(kind);
    return row == null || !row.has(channel) || row.get(channel).asBoolean(true);
  }

  /** Channels configured and switched on for this kind. */
  public static List<String> enabledFor(Handle h, String kind) {
    JsonNode matrix = SettingsService.get(h, "notify.matrix").orElse(null);
    List<String> out = new ArrayList<>();
    for (String c : ALL) {
      if (config(h, c).isPresent() && matrixOn(matrix, kind, c)) {
        out.add(c);
      }
    }
    return out;
  }

  public static void send(String channel, JsonNode cfg, Message m) throws IOException {
    switch (channel) {
      case "ntfy" -> ntfy(cfg, m);
      case "discord" -> discord(cfg, m);
      case "email" -> email(cfg, m);
      default ->
          throw new ValidationException("channel_invalid", "channel", "Unknown channel " + channel);
    }
  }

  static String text(JsonNode cfg, String key) {
    JsonNode n = cfg.get(key);
    return n == null || n.isNull() ? null : n.asText();
  }

  static void ntfy(JsonNode cfg, Message m) throws IOException {
    String url = text(cfg, "url");
    String topic = text(cfg, "topic");
    if (url == null || topic == null) {
      throw new ValidationException("ntfy_config", "notify.ntfy", "ntfy needs url and topic.");
    }
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create(url.replaceAll("/+$", "") + "/" + topic))
            .timeout(Duration.ofSeconds(10))
            .header("Title", ascii(m.title()))
            .header(
                "Priority",
                m.kind().endsWith("overdue") || m.kind().equals("print_failed")
                    ? "high"
                    : "default")
            .header("Tags", m.kind())
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    m.body() == null ? m.title() : m.body(), StandardCharsets.UTF_8));
    String token = text(cfg, "token");
    if (token != null && !token.isBlank()) {
      b.header("Authorization", "Bearer " + token);
    }
    check(b.build(), "ntfy");
  }

  /** HTTP headers must be ASCII: ntfy also accepts RFC 2047, but plain ASCII is safest. */
  static String ascii(String s) {
    String n =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    return n.replace('ł', 'l').replace('Ł', 'L').replaceAll("[^\\x20-\\x7e]", "?");
  }

  static void discord(JsonNode cfg, Message m) throws IOException {
    String url = text(cfg, "webhook");
    if (url == null) {
      throw new ValidationException(
          "discord_config", "notify.discord", "Discord needs a webhook URL.");
    }
    String content = "**" + m.title() + "**" + (m.body() == null ? "" : "\n" + m.body());
    if (content.length() > 1900) {
      content = content.substring(0, 1899) + "…";
    }
    HttpRequest r =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    Json.write(Map.of("content", content)), StandardCharsets.UTF_8))
            .build();
    check(r, "Discord");
  }

  static void check(HttpRequest r, String what) throws IOException {
    try {
      HttpResponse<String> resp = HTTP.send(r, HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() / 100 != 2) {
        throw new IOException(what + " answered " + resp.statusCode() + ": " + resp.body());
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    }
  }

  static void email(JsonNode cfg, Message m) throws IOException {
    String host = text(cfg, "host");
    String to = text(cfg, "to");
    String from = text(cfg, "from");
    if (host == null || to == null || from == null) {
      throw new ValidationException(
          "email_config", "notify.email", "Email needs host, from and to.");
    }
    int port = cfg.has("port") ? cfg.get("port").asInt(587) : 587;
    String security = cfg.has("security") ? cfg.get("security").asText("starttls") : "starttls";
    Properties p = new Properties();
    p.put("mail.smtp.host", host);
    p.put("mail.smtp.port", String.valueOf(port));
    p.put("mail.smtp.connectiontimeout", "10000");
    p.put("mail.smtp.timeout", "10000");
    if ("starttls".equals(security)) {
      p.put("mail.smtp.starttls.enable", "true");
      p.put("mail.smtp.starttls.required", "true");
    } else if ("ssl".equals(security)) {
      p.put("mail.smtp.ssl.enable", "true");
    }
    String user = text(cfg, "user");
    String password = text(cfg, "password");
    boolean auth = user != null && !user.isBlank();
    p.put("mail.smtp.auth", String.valueOf(auth));
    Session s = Session.getInstance(p);
    try {
      MimeMessage msg = new MimeMessage(s);
      msg.setFrom(new InternetAddress(from));
      msg.setRecipients(jakarta.mail.Message.RecipientType.TO, InternetAddress.parse(to));
      msg.setSubject("[HomelabInv] " + m.title(), "UTF-8");
      String body = m.body() == null ? m.title() : m.body();
      MimeBodyPart plain = new MimeBodyPart();
      plain.setText(body, "UTF-8");
      MimeBodyPart html = new MimeBodyPart();
      html.setContent(
          "<html><body><h3>"
              + esc(m.title())
              + "</h3><pre style=\"font-family:sans-serif\">"
              + esc(body)
              + "</pre></body></html>",
          "text/html; charset=UTF-8");
      MimeMultipart mp = new MimeMultipart("alternative");
      mp.addBodyPart(plain);
      mp.addBodyPart(html);
      msg.setContent(mp);
      if (auth) {
        Transport.send(msg, user, password);
      } else {
        Transport.send(msg);
      }
    } catch (jakarta.mail.MessagingException e) {
      throw new IOException("Email failed: " + e.getMessage(), e);
    }
  }

  static String esc(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
