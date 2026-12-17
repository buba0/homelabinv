package dev.homelabinv.core.setup;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * The setup wizard's own strings ({@code dev/homelabinv/core/setup/messages*.properties}). A
 * package-qualified bundle, so it can't clash with the app-wide {@code messages} bundle that the
 * resource-bundle move will bring (RELEASE-PREP 4.2, language).
 */
public final class SetupMessages {
  public static final String BUNDLE = "dev.homelabinv.core.setup.messages";

  private final ResourceBundle bundle;
  private final Locale locale;

  private SetupMessages(Locale locale) {
    this.locale = locale;
    this.bundle =
        ResourceBundle.getBundle(
            BUNDLE,
            locale,
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
  }

  /** Strings for {@code language}: system, en or pl (other system languages fall back to en). */
  public static SetupMessages forLanguage(String language) {
    Locale l =
        switch (language == null ? "system" : language) {
          case "pl" -> Locale.forLanguageTag("pl");
          case "en" -> Locale.ROOT;
          default ->
              "pl".equals(Locale.getDefault().getLanguage())
                  ? Locale.forLanguageTag("pl")
                  : Locale.ROOT;
        };
    return new SetupMessages(l);
  }

  public Locale locale() {
    return locale;
  }

  public String get(String key, Object... args) {
    String s;
    try {
      s = bundle.getString(key);
    } catch (MissingResourceException e) {
      return key;
    }
    return args.length == 0 ? s : new MessageFormat(s, locale).format(args);
  }
}
