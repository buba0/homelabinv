package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PdfSheet;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Toast;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Prints reserved labels (PENDING-LABELS.md 3.3 step 2): a DYMO with more than one label opens the
 * one-by-one window (3.6); Zebra and other printers get one job with every label in code order; a
 * PDF sheet is written (starting at a chosen position) and opened. The labels go pending when the
 * print is recorded; a failure leaves them reserved for the batch bar's Print again.
 */
public final class BatchPrinter {
  /** "PDF sheet" in the printer combo when no PDF printer is set up (3.2). */
  public static final Printer PDF_SHEET =
      new Printer(null, "PDF sheet", "pdf", "", null, "sheet", 300, "", false, Map.of(), 0);

  /** Opens a written PDF (tests replace it). */
  public static Consumer<Path> openPdf =
      p -> {
        try {
          if (java.awt.Desktop.isDesktopSupported()) {
            java.awt.Desktop.getDesktop().open(p.toFile());
          }
        } catch (java.io.IOException | RuntimeException e) {
          // the toast says where the PDF is
        }
      };

  private BatchPrinter() {}

  /** True when this printer and count go through the one-by-one window (3.6, 7.9 batch of 1). */
  public static boolean oneByOne(Printer p, int labels, int copies) {
    return p != null && "dymo_d1".equals(p.family()) && labels * Math.max(1, copies) > 1;
  }

  /**
   * Prints {@code codes} on {@code p} with {@code template}. {@code pdfStart}: the first free
   * position on a half-used sheet (0-based). {@code done} runs on the EDT when printing finished or
   * stopped (the labels may still be reserved).
   */
  public static void print(
      Window owner,
      AppContext ctx,
      Printer p,
      LabelTemplate template,
      List<String> codes,
      int copies,
      int pdfStart,
      Runnable done) {
    if (p == null || codes.isEmpty()) {
      done.run();
      return;
    }
    List<String> sorted = new ArrayList<>(codes);
    sorted.sort(null); // ascending code order (3.3)
    if (oneByOne(p, sorted.size(), copies)) {
      if (OneByOneWindow.start(owner, ctx, p, template, sorted, copies, done) == null) {
        done.run();
      }
      return;
    }
    if ("sheet".equals(p.family())) {
      Background.run(
          () -> pdf(ctx, p, template, sorted, copies, pdfStart),
          path -> {
            Toast.show(owner, sorted.size() + " labels: PDF saved to " + path);
            openPdf.accept(path);
            FillWindow.changed();
            done.run();
          },
          e -> {
            ErrorDialog.show(owner, e);
            done.run();
          });
      return;
    }
    Background.run(
        () ->
            new PrintService(ctx.db())
                .print(
                    ctx.actor(),
                    p,
                    template,
                    sorted.stream().map(PrintService::blankTarget).toList(),
                    copies),
        o -> {
          String msg =
              switch (o.mode()) {
                case "queued" ->
                    sorted.size()
                        + " labels queued for "
                        + p.agentName()
                        + (o.warning() == null ? "" : ". " + o.warning());
                default -> sorted.size() + " labels sent to " + p.name();
              };
          Toast.show(owner, msg);
          FillWindow.changed();
          done.run();
        },
        e -> {
          ErrorDialog.show(owner, e); // the labels stay reserved: the batch bar offers Print again
          FillWindow.changed();
          done.run();
        });
  }

  /** Writes the PDF sheet and records the labels as printed (a PDF counts as printed when made). */
  static Path pdf(
      AppContext ctx, Printer p, LabelTemplate template, List<String> codes, int copies, int start)
      throws java.io.IOException {
    List<PrintService.Target> targets = codes.stream().map(PrintService::blankTarget).toList();
    List<LabelTemplate> each = new ArrayList<>();
    for (int i = 0; i < targets.size(); i++) {
      each.add(template);
    }
    PrintService.Rendered r = PrintService.renderEach(p, each, targets, copies);
    byte[] bytes = PdfSheet.render(r.previews(), Math.max(0, start));
    Path f = Files.createTempFile("homelabinv-labels-", ".pdf");
    Files.write(f, bytes);
    ctx.db()
        .jdbi()
        .useTransaction(
            h ->
                LabelPoolService.printed(
                    h, codes, template == null ? null : template.id(), p.id()));
    return f;
  }
}
