package openlauncher.agent;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.LinkedBlockingQueue;

/** workspace\logs\agent.log. Lines are written by a thread of their own, so a slow disk never holds up E-Sys's window. */
final class Log {
  private static final File FILE = Props.dir("log");
  private static final LinkedBlockingQueue<String> QUEUE = new LinkedBlockingQueue<>();

  static {
    if (FILE != null) {
      Thread t = new Thread(() -> {
        while (true) {
          try { write(QUEUE.take()); } catch (InterruptedException e) { return; }
        }
      }, "OpenLauncher-Log");
      t.setDaemon(true);
      t.start();
      Runtime.getRuntime().addShutdownHook(new Thread(Log::flush, "OpenLauncher-LogFlush"));
    }
  }

  private Log() { }

  static void log(String msg) {
    if (FILE == null) return;
    QUEUE.add("[" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date()) + "] " + msg + "\r\n");
  }

  /** Writes what's still waiting (before the process ends). */
  static void flush() {
    String line;
    while ((line = QUEUE.poll()) != null) write(line);
  }

  private static synchronized void write(String first) {
    StringBuilder sb = new StringBuilder(first);
    String line;
    while ((line = QUEUE.poll()) != null) sb.append(line);
    try (OutputStream out = Files.newOutputStream(FILE.toPath(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
      out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      // a log that can't be written must never disturb E-Sys
    }
  }

  static File dir() {
    return FILE == null ? null : FILE.getParentFile();
  }

  /** An exception in one line, with the cause that matters when reflection wrapped it. */
  static String why(Throwable e) {
    Throwable c = e;
    while (c instanceof java.lang.reflect.InvocationTargetException && c.getCause() != null) c = c.getCause();
    return String.valueOf(c);
  }
}
