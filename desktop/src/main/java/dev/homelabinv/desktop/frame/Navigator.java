package dev.homelabinv.desktop.frame;

import java.awt.CardLayout;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.swing.JPanel;

/** Card centre with Back/Forward history, max 50 entries (SPEC 12.3). */
public final class Navigator {
  /** One history entry. */
  public record Place(String screen, Object arg) {}

  private static final int MAX = 50;
  private final CardLayout cards = new CardLayout();
  private final JPanel centre = new JPanel(cards);
  private final Map<String, Screen> screens = new LinkedHashMap<>();
  private final Deque<Place> back = new ArrayDeque<>();
  private final Deque<Place> forward = new ArrayDeque<>();
  private Place current;
  private int shows;
  private long shownAt;
  private Runnable onChange = () -> {};

  public JPanel centre() {
    return centre;
  }

  public void register(Screen s) {
    screens.put(s.id(), s);
    centre.add(s.component(), s.id());
  }

  public Screen screen(String id) {
    return screens.get(id);
  }

  public Map<String, Screen> screens() {
    return screens;
  }

  public void onChange(Runnable r) {
    onChange = r;
  }

  public Place current() {
    return current;
  }

  public void go(String screen, Object arg) {
    Place p = new Place(screen, arg);
    if (Objects.equals(p, current)) {
      screens.get(screen).refresh();
      return;
    }
    if (current != null) {
      back.push(current);
      while (back.size() > MAX) {
        back.removeLast();
      }
    }
    forward.clear();
    show(p);
  }

  public boolean canBack() {
    return !back.isEmpty();
  }

  public boolean canForward() {
    return !forward.isEmpty();
  }

  public void back() {
    if (back.isEmpty()) {
      return;
    }
    forward.push(current);
    show(back.pop());
  }

  public void forward() {
    if (forward.isEmpty()) {
      return;
    }
    back.push(current);
    show(forward.pop());
  }

  /**
   * A change made on the screen in front joins the history without opening anything (FILTERS 7.3: a
   * filter change on a list): {@code was} goes on the Back stack (what Back reopens), {@code now}
   * becomes the current place. Forward history is dropped, as for {@link #go}.
   */
  public void record(Place was, Place now) {
    if (current == null || !current.screen().equals(now.screen())) {
      return;
    }
    back.push(was);
    while (back.size() > MAX) {
      back.removeLast();
    }
    forward.clear();
    current = now;
    onChange.run();
  }

  /** How many times a place was shown (go, Back, Forward): a new number = a new place. */
  public int shows() {
    return shows;
  }

  /** When the current place was shown ({@link System#currentTimeMillis}). */
  public long shownAt() {
    return shownAt;
  }

  public void refresh() {
    if (current != null) {
      screens.get(current.screen()).refresh();
    }
  }

  private void show(Place p) {
    current = p;
    shows++;
    shownAt = System.currentTimeMillis();
    Screen s = screens.get(p.screen());
    s.open(p.arg());
    cards.show(centre, s.id());
    onChange.run();
  }
}
