package dev.homelabinv.core.db;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.core.statement.StatementCustomizer;

/**
 * Cancels the database statements of one piece of work (FILTERS.md 8.6: a newer filter cancels the
 * running list query). Work run through {@link #run} on a thread registers every statement it
 * executes (a Jdbi customizer installed by {@link Database}); {@link #cancel} from any thread calls
 * {@link Statement#cancel()} on the running one (MySQL: {@code KILL QUERY} on a side connection)
 * and makes the work's next statement fail at once. The connection stays usable.
 */
public final class QueryCancel {
  private static final ThreadLocal<QueryCancel> CURRENT = new ThreadLocal<>();

  private final Set<Statement> running = ConcurrentHashMap.newKeySet();
  private volatile boolean cancelled;

  /** Thrown by work whose token was cancelled before a statement started. */
  public static final class Cancelled extends RuntimeException {
    private static final long serialVersionUID = 1L;

    Cancelled() {
      super("Query cancelled: a newer one replaced it.");
    }
  }

  /** Runs {@code work} on this thread with its statements tied to this token. */
  public <T> T run(Callable<T> work) throws Exception {
    QueryCancel outer = CURRENT.get();
    CURRENT.set(this);
    try {
      if (cancelled) {
        throw new Cancelled();
      }
      return work.call();
    } finally {
      if (outer == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(outer);
      }
    }
  }

  /** Cancels statements on a side thread: MySQL's cancel opens a connection (not on the EDT). */
  private static final java.util.concurrent.ExecutorService CANCELLER =
      java.util.concurrent.Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "query-cancel");
            t.setDaemon(true);
            return t;
          });

  /**
   * Cancels the running statement (if any) and every later one of this work. Any thread, returns at
   * once: the statement is cancelled on a side thread.
   */
  public void cancel() {
    cancelled = true;
    if (running.isEmpty()) {
      return;
    }
    List<Statement> now = List.copyOf(running);
    CANCELLER.execute(
        () -> {
          for (Statement s : now) {
            if (!running.contains(s)) {
              continue; // finished meanwhile
            }
            try {
              s.cancel();
            } catch (SQLException | RuntimeException e) {
              // already finished or closed (Connector/J throws NPE then): nothing to cancel
            }
          }
        });
  }

  public boolean cancelled() {
    return cancelled;
  }

  /** Whether {@code e} (or a cause) is a cancelled query rather than a real error. */
  public static boolean isCancel(Throwable e) {
    for (Throwable c = e; c != null; c = c.getCause()) {
      if (c instanceof Cancelled
          || c instanceof SQLException s
              && (s.getErrorCode() == 1317 || "70100".equals(s.getSQLState()))) {
        return true;
      }
      if (c.getClass().getSimpleName().equals("MySQLStatementCancelledException")) {
        return true;
      }
    }
    return false;
  }

  /** Registers statements with the token of the current thread (installed on every Jdbi). */
  static final StatementCustomizer CUSTOMIZER =
      new StatementCustomizer() {
        @Override
        public void beforeExecution(PreparedStatement stmt, StatementContext ctx)
            throws SQLException {
          QueryCancel q = CURRENT.get();
          if (q == null) {
            return;
          }
          q.running.add(stmt);
          ctx.addCleanable(() -> q.running.remove(stmt));
          if (q.cancelled) { // cancelled between two statements, or just before this one
            q.running.remove(stmt);
            throw new SQLException("Query cancelled: a newer one replaced it.", "70100", 1317);
          }
        }

        @Override
        public void afterExecution(PreparedStatement stmt, StatementContext ctx) {
          QueryCancel q = CURRENT.get();
          if (q != null) {
            q.running.remove(stmt); // done: a late cancel must not reach the next statement
          }
        }
      };
}
