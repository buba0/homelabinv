package dev.homelabinv.desktop.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.Icon;

/**
 * The app's icon set (FIXES F-18a): line icons on a 24-unit grid, drawn as vectors, so they are
 * sharp on Retina screens and at any UI scale. Sizes 16, 20 and 24. Drawn in the component's
 * foreground colour unless a colour is given. Original drawings in the style of outline icon sets.
 */
public final class Icons {
  /** Every icon name, for the tests and the command palette. */
  public static final List<String> NAMES =
      List.of(
          "search",
          "plus",
          "back",
          "forward",
          "up",
          "print",
          "move",
          "edit",
          "delete",
          "item",
          "location",
          "rack",
          "site",
          "street",
          "tag",
          "scan",
          "settings",
          "warning",
          "info",
          "error",
          "check",
          "close",
          "copy",
          "link",
          "chevron-down",
          "chevron-right",
          "empty",
          "refresh",
          "shelf",
          "room",
          "user",
          "loan",
          "stock",
          "wrench",
          "chart",
          "activity",
          "dashboard");

  private Icons() {}

  public static Icon get(String name, int size) {
    return get(name, size, null);
  }

  public static Icon get(String name, int size, Color color) {
    String custom = dev.homelabinv.core.service.IconService.customName(name);
    if (custom != null) {
      // your own icon (synced from the database); looked up at paint time so it appears as soon
      // as the cache has it, with the tag icon until then
      Icon fallback = get("tag", size, color);
      return new Icon() {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
          Icon i = CustomIcons.get(custom, size);
          (i != null ? i : fallback).paintIcon(c, g, x, y);
        }

        @Override
        public int getIconWidth() {
          return size;
        }

        @Override
        public int getIconHeight() {
          return size;
        }
      };
    }
    Consumer<Graphics2D> d = drawing(name);
    return new Icon() {
      @Override
      public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.translate(x, y);
        g2.scale(size / 24.0, size / 24.0);
        Color col = color != null ? color : c != null ? c.getForeground() : Tokens.TEXT.color();
        if (c != null && !c.isEnabled()) {
          col = Tokens.MUTED_TEXT.color();
        }
        g2.setColor(col);
        g2.setStroke(new BasicStroke(1.75f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        d.accept(g2);
        g2.dispose();
      }

      @Override
      public int getIconWidth() {
        return size;
      }

      @Override
      public int getIconHeight() {
        return size;
      }
    };
  }

  private static Line2D line(double x1, double y1, double x2, double y2) {
    return new Line2D.Double(x1, y1, x2, y2);
  }

  private static Path2D poly(boolean closed, double... xy) {
    Path2D p = new Path2D.Double();
    p.moveTo(xy[0], xy[1]);
    for (int i = 2; i < xy.length; i += 2) {
      p.lineTo(xy[i], xy[i + 1]);
    }
    if (closed) {
      p.closePath();
    }
    return p;
  }

  private static RoundRectangle2D rect(double x, double y, double w, double h, double r) {
    return new RoundRectangle2D.Double(x, y, w, h, r, r);
  }

  private static Ellipse2D circle(double cx, double cy, double r) {
    return new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r);
  }

  static Consumer<Graphics2D> drawing(String name) {
    return switch (name) {
      case "search" ->
          g -> {
            g.draw(circle(10, 10, 6));
            g.draw(line(14.5, 14.5, 20, 20));
          };
      case "plus" ->
          g -> {
            g.draw(line(12, 5, 12, 19));
            g.draw(line(5, 12, 19, 12));
          };
      case "back" -> g -> g.draw(poly(false, 15, 5, 8, 12, 15, 19));
      case "forward" -> g -> g.draw(poly(false, 9, 5, 16, 12, 9, 19));
      case "up" ->
          g -> {
            g.draw(poly(false, 6, 11, 12, 5, 18, 11));
            g.draw(line(12, 5, 12, 19));
          };
      case "chevron-down" -> g -> g.draw(poly(false, 6, 9, 12, 15, 18, 9));
      case "chevron-right" -> g -> g.draw(poly(false, 9, 6, 15, 12, 9, 18));
      case "print" ->
          g -> {
            g.draw(rect(4, 9, 16, 8, 2));
            g.draw(poly(false, 7, 9, 7, 4, 17, 4, 17, 9));
            g.draw(rect(7, 14, 10, 6, 1));
          };
      case "move" ->
          g -> {
            g.draw(line(4, 12, 20, 12));
            g.draw(poly(false, 16, 8, 20, 12, 16, 16));
            g.draw(poly(false, 8, 8, 4, 12, 8, 16));
          };
      case "edit" ->
          g -> {
            g.draw(poly(true, 15, 5, 19, 9, 9, 19, 5, 19, 5, 15));
            g.draw(line(13, 7, 17, 11));
          };
      case "delete" ->
          g -> {
            g.draw(line(4, 7, 20, 7));
            g.draw(poly(false, 9, 7, 9, 4, 15, 4, 15, 7));
            g.draw(poly(false, 6, 7, 7, 20, 17, 20, 18, 7));
            g.draw(line(10, 11, 10, 16));
            g.draw(line(14, 11, 14, 16));
          };
      case "item" ->
          g -> {
            g.draw(poly(true, 12, 3, 20, 7.5, 20, 16.5, 12, 21, 4, 16.5, 4, 7.5));
            g.draw(poly(false, 4, 7.5, 12, 12, 20, 7.5));
            g.draw(line(12, 12, 12, 21));
          };
      case "location" ->
          g -> {
            Path2D p = new Path2D.Double();
            p.moveTo(12, 21);
            p.curveTo(7, 15, 5, 12, 5, 9.5);
            p.curveTo(5, 5.5, 8.1, 3, 12, 3);
            p.curveTo(15.9, 3, 19, 5.5, 19, 9.5);
            p.curveTo(19, 12, 17, 15, 12, 21);
            g.draw(p);
            g.draw(circle(12, 9.5, 2.5));
          };
      case "rack" ->
          g -> {
            g.draw(rect(5, 3, 14, 18, 2));
            g.draw(line(5, 9, 19, 9));
            g.draw(line(5, 15, 19, 15));
            g.fill(circle(8, 6, 0.9));
            g.fill(circle(8, 12, 0.9));
            g.fill(circle(8, 18, 0.9));
          };
      case "shelf" ->
          g -> {
            g.draw(line(4, 4, 4, 20));
            g.draw(line(20, 4, 20, 20));
            g.draw(line(4, 9, 20, 9));
            g.draw(line(4, 15, 20, 15));
          };
      case "room" ->
          g -> {
            g.draw(rect(4, 4, 16, 16, 2));
            g.draw(line(14, 20, 14, 13));
            g.draw(line(14, 13, 20, 13));
          };
      case "site" ->
          g -> {
            g.draw(poly(false, 3, 11, 12, 4, 21, 11));
            g.draw(poly(false, 6, 9, 6, 20, 18, 20, 18, 9));
            g.draw(poly(false, 10, 20, 10, 14, 14, 14, 14, 20));
          };
      case "street" ->
          g -> {
            g.draw(line(7, 20, 10, 4));
            g.draw(line(17, 20, 14, 4));
            g.draw(line(12, 18, 12, 15));
            g.draw(line(12, 12, 12, 9));
            g.draw(line(12, 6, 12, 5));
          };
      case "tag" ->
          g -> {
            g.draw(poly(true, 4, 4, 12, 4, 20, 12, 12, 20, 4, 12));
            g.fill(circle(8.5, 8.5, 1.3));
          };
      case "scan" ->
          g -> {
            g.draw(poly(false, 4, 8, 4, 4, 8, 4));
            g.draw(poly(false, 16, 4, 20, 4, 20, 8));
            g.draw(poly(false, 20, 16, 20, 20, 16, 20));
            g.draw(poly(false, 8, 20, 4, 20, 4, 16));
            g.draw(line(8, 12, 16, 12));
          };
      case "settings" ->
          g -> {
            g.draw(circle(12, 12, 3));
            for (int i = 0; i < 8; i++) {
              double a = Math.PI / 4 * i;
              g.draw(
                  line(
                      12 + Math.cos(a) * 6.5,
                      12 + Math.sin(a) * 6.5,
                      12 + Math.cos(a) * 8.5,
                      12 + Math.sin(a) * 8.5));
            }
            g.draw(circle(12, 12, 6.5));
          };
      case "warning" ->
          g -> {
            g.draw(poly(true, 12, 4, 21, 19.5, 3, 19.5));
            g.draw(line(12, 10, 12, 14));
            g.fill(circle(12, 17, 0.9));
          };
      case "info" ->
          g -> {
            g.draw(circle(12, 12, 9));
            g.draw(line(12, 11, 12, 16.5));
            g.fill(circle(12, 7.8, 0.9));
          };
      case "error" ->
          g -> {
            g.draw(circle(12, 12, 9));
            g.draw(line(9, 9, 15, 15));
            g.draw(line(15, 9, 9, 15));
          };
      case "check" -> g -> g.draw(poly(false, 5, 12.5, 10, 17, 19, 7));
      case "close" ->
          g -> {
            g.draw(line(6, 6, 18, 18));
            g.draw(line(18, 6, 6, 18));
          };
      case "copy" ->
          g -> {
            g.draw(rect(8, 8, 12, 12, 2));
            g.draw(poly(false, 16, 8, 16, 4, 4, 4, 4, 16, 8, 16));
          };
      case "link" ->
          g -> {
            g.draw(rect(3, 9, 9, 6, 6));
            g.draw(rect(12, 9, 9, 6, 6));
            g.draw(line(9, 12, 15, 12));
          };
      case "empty" ->
          g -> {
            g.draw(poly(true, 3, 13, 6, 5, 18, 5, 21, 13, 21, 19, 3, 19));
            g.draw(poly(false, 3, 13, 8, 13, 9.5, 15.5, 14.5, 15.5, 16, 13, 21, 13));
          };
      case "refresh" ->
          g -> {
            g.draw(new Arc2D.Double(5, 5, 14, 14, 30, 300, Arc2D.OPEN));
            g.draw(poly(false, 17.5, 3.5, 18.5, 8, 14, 9));
          };
      case "user" ->
          g -> {
            g.draw(circle(12, 8, 4));
            g.draw(new Arc2D.Double(5, 14, 14, 12, 0, 180, Arc2D.OPEN));
          };
      case "loan" ->
          g -> {
            g.draw(line(4, 9, 18, 9));
            g.draw(poly(false, 15, 6, 18, 9, 15, 12));
            g.draw(line(20, 15, 6, 15));
            g.draw(poly(false, 9, 12, 6, 15, 9, 18));
          };
      case "stock" ->
          g -> {
            g.draw(rect(4, 12, 7, 8, 1));
            g.draw(rect(13, 12, 7, 8, 1));
            g.draw(rect(8.5, 4, 7, 8, 1));
          };
      case "wrench" ->
          g -> {
            g.draw(poly(false, 14, 4, 11, 7, 12, 11, 4.5, 18.5, 5.5, 19.5, 13, 12, 17, 13, 20, 10));
            g.draw(new Arc2D.Double(12, 3, 9, 9, 90, 180, Arc2D.OPEN));
          };
      case "chart" ->
          g -> {
            g.draw(poly(false, 4, 4, 4, 20, 20, 20));
            g.draw(line(9, 16, 9, 12));
            g.draw(line(13, 16, 13, 8));
            g.draw(line(17, 16, 17, 10));
          };
      case "activity" -> g -> g.draw(poly(false, 3, 12, 7, 12, 10, 5, 14, 19, 17, 12, 21, 12));
      case "dashboard" ->
          g -> {
            g.draw(rect(4, 4, 7, 9, 1.5));
            g.draw(rect(13, 4, 7, 5, 1.5));
            g.draw(rect(4, 15, 7, 5, 1.5));
            g.draw(rect(13, 11, 7, 9, 1.5));
          };
      default -> g -> g.draw(circle(12, 12, 8));
    };
  }
}
