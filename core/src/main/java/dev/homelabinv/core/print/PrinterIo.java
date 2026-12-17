package dev.homelabinv.core.print;

import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.PrinterException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;

/**
 * Sends a finished payload to a printer (SPEC 6.3 connection options). Used by direct printing and
 * by the agent. {@link #hidOpener} is swapped by tests for a fake DYMO.
 */
public final class PrinterIo {
  /** TCP connect and write timeout (SPEC 6.7: 3 s). */
  public static final int TCP_TIMEOUT_MS = 3000;

  /** Opens a DYMO by connection string. */
  public static volatile Function<String, HidTransport> hidOpener = DymoUsb::open;

  private PrinterIo() {}

  public static void send(Printer p, String kind, byte[] payload) {
    switch (kind) {
      case "zpl" -> sendRaw(p.connection(), payload);
      case "dymo_raster" -> sendDymo(p.connection(), Payloads.readDymo(payload));
      case "png" -> sendPng(p.connection(), Payloads.readPng(payload));
      default -> throw new PrinterException("Unknown payload kind " + kind);
    }
  }

  /** ZPL (or any raw bytes) to tcp://, raw:<queue> or file:<path>. */
  public static void sendRaw(String connection, byte[] data) {
    if (connection.startsWith("tcp://")) {
      URI u = URI.create(connection);
      int port = u.getPort() < 0 ? 9100 : u.getPort();
      try (Socket s = new Socket()) {
        s.connect(new InetSocketAddress(u.getHost(), port), TCP_TIMEOUT_MS);
        s.setSoTimeout(TCP_TIMEOUT_MS);
        OutputStream o = s.getOutputStream();
        o.write(data);
        o.flush();
      } catch (java.net.SocketTimeoutException e) {
        throw new PrinterException("Printer timed out (" + u.getHost() + ":" + port + ").", e);
      } catch (IOException e) {
        throw new PrinterException(
            "Can't reach printer " + u.getHost() + ":" + port + ": " + e.getMessage(), e);
      }
    } else if (connection.startsWith("raw:")) {
      printService(connection.substring(4), DocFlavor.BYTE_ARRAY.AUTOSENSE, data);
    } else if (connection.startsWith("file:")) {
      try {
        Files.write(Path.of(connection.substring(5)), data);
      } catch (IOException e) {
        throw new PrinterException("Can't write to " + connection + ": " + e.getMessage(), e);
      }
    } else {
      throw new PrinterException("Unsupported connection for raw printing: " + connection);
    }
  }

  static void sendDymo(String connection, List<List<byte[]>> labels) {
    try (HidTransport t = hidOpener.apply(connection)) {
      for (List<byte[]> lines : labels) {
        byte[] status = DymoProtocol.print(t, lines);
        if (DymoProtocol.noTape(status)) {
          throw new PrinterException("No tape in the DYMO.");
        }
      }
    } catch (IOException e) {
      throw new PrinterException("DYMO error: " + e.getMessage(), e);
    }
  }

  /** javaprint driver: PNG labels through javax.print to a named OS printer. */
  static void sendPng(String connection, List<BufferedImage> images) {
    String name = connection.startsWith("raw:") ? connection.substring(4) : connection;
    for (BufferedImage img : images) {
      printService(name, DocFlavor.BYTE_ARRAY.PNG, Payloads.pngBytes(img));
    }
  }

  private static void printService(String name, DocFlavor flavor, byte[] data) {
    PrintService ps = null;
    for (PrintService s : PrintServiceLookup.lookupPrintServices(flavor, null)) {
      if (s.getName().equalsIgnoreCase(name)) {
        ps = s;
      }
    }
    if (ps == null) {
      throw new PrinterException("Printer not found: OS print queue \"" + name + "\".");
    }
    try {
      DocPrintJob job = ps.createPrintJob();
      Doc doc = new SimpleDoc(data, flavor, null);
      job.print(doc, null);
    } catch (PrintException e) {
      throw new PrinterException("Print queue error: " + e.getMessage(), e);
    }
  }
}
