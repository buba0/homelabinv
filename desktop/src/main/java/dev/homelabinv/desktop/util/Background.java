package dev.homelabinv.desktop.util;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.SwingWorker;

/** Runs database work off the EDT (SPEC 12.5). Callbacks run on the EDT. */
public final class Background {
  private Background() {}

  public static <T> SwingWorker<T, Void> run(
      Callable<T> task, Consumer<T> onSuccess, Consumer<Throwable> onError) {
    SwingWorker<T, Void> w =
        new SwingWorker<>() {
          @Override
          protected T doInBackground() throws Exception {
            return task.call();
          }

          @Override
          protected void done() {
            try {
              onSuccess.accept(get());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            } catch (ExecutionException e) {
              onError.accept(e.getCause() != null ? e.getCause() : e);
            }
          }
        };
    w.execute();
    return w;
  }
}
