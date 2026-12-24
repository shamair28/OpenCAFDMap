package openlauncher.agent;

import com.bmw.esys.domain.psdz.PsdzConfiguration;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.transform.Transformer;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Headless: decrypts the CAFDs of the user's own PSdZData with E-Sys's own PsdZ, on several threads. Runs on this computer only; the decrypted files stay
 * in the workspace.
 * <pre>
 * Decrypt &lt;outDir&gt; &lt;mainSeries|ALL&gt; &lt;fafpOut&gt; [limit] [filter]
 * </pre>
 * filter: comma-separated CAFD ids (00001ef6: every version) or exact files (00001ef6.caf.006_064_013); "-": no CAFDs, only the FA-to-FP mapping.
 *
 * <p>Writes outDir\cafd_ID_VERSION.xml.gz for every CAFD whose fpInfo lists the main series, and fafpOut, the newest FA-to-FP mapping of that series.
 * manifest.tsv (file, keep | skip | err, series or error) lets the next run leave out what's known. Progress goes to stderr, one line each, starting with
 * PROGRESS, NOTE, ERR or DONE. Exit code: 0 = done; 3 = done, but some files could not be decrypted (the next run tries them again, callers keep the
 * rest); anything else = failed.
 */
public final class Decrypt {
  private static final int SOME_FAILED = 3;
  private static final Pattern CAFD = Pattern.compile("(?i)cafd_([0-9a-f]{8})\\.caf\\.(\\d{3}_\\d{3}_\\d{3})");
  private static final Pattern MAPPING = Pattern.compile("(?i)fafp_[0-9a-f]{8}\\.fap\\.(\\d{3}_\\d{3}_\\d{3})");

  private final File outDir;
  private final String series;
  private final long t0 = System.nanoTime();
  private final List<File> outOfMemory = Collections.synchronizedList(new ArrayList<>());
  private BufferedWriter manifest;
  private int done, kept, errors;

  private Decrypt(File outDir, String series) {
    this.outDir = outDir;
    this.series = series;
  }

  static void say(String s) { System.err.println(s); }

  private long seconds() { return Math.round((System.nanoTime() - t0) / 1e9); }

  public static void main(String[] a) throws Exception {
    File out = new File(a[0]), fafp = a.length > 2 && !a[2].isEmpty() ? new File(a[2]) : null;
    String series = a.length > 1 && !a[1].isEmpty() ? a[1] : "G020";
    int limit = a.length > 3 ? Math.max(0, Text.number(a[3])) : 0;
    Set<String> filter = a.length > 4 && !a[4].isEmpty() ? new HashSet<>(Arrays.asList(a[4].toLowerCase(Locale.ROOT).split(","))) : null;
    if (fafp != null && series.equals("ALL")) throw new IllegalArgumentException("the FA-to-FP mapping needs a main series");
    PsdzConfiguration.getInstance().setPsdzRoot();
    Decrypt d = new Decrypt(out, series);
    if (filter == null || !filter.equals(Collections.singleton("-"))) d.cafds(limit, filter);
    if (fafp != null) d.mapping(fafp);
    say("DONE " + d.done + " processed, " + d.kept + " kept, " + d.errors + " errors, " + d.seconds() + "s");
    System.exit(d.errors > 0 ? SOME_FAILED : 0);
  }

  // ---------------------------------------------------------------- CAFDs

  /** file name -> {status, series list}, from this folder and, for files other series' folders already looked into, from theirs */
  private Map<String, String[]> known() throws IOException {
    Map<String, String[]> m = new HashMap<>();
    File[] others = series.equals("ALL") || outDir.getAbsoluteFile().getParentFile() == null ? null : outDir.getAbsoluteFile().getParentFile().listFiles(File::isDirectory);
    if (others != null) {
      for (File o : others) {
        if (o.getName().equals(outDir.getName())) continue;
        for (Map.Entry<String, String[]> e : manifest(new File(o, "manifest.tsv")).entrySet()) {
          // which series a CAFD serves is a fact about the file: one that doesn't serve ours needn't be decrypted to find out again
          String[] v = e.getValue();
          if (!v[0].equals("err") && !v[1].isEmpty() && !Arrays.asList(v[1].split(",")).contains(series)) m.put(e.getKey(), new String[] { "skip", v[1] });
        }
      }
    }
    m.putAll(manifest(new File(outDir, "manifest.tsv")));
    return m;
  }

  private static Map<String, String[]> manifest(File f) throws IOException {
    Map<String, String[]> m = new HashMap<>();
    if (!f.isFile()) return m;
    for (String line : Files.readAllLines(f.toPath(), Charset.defaultCharset())) {
      String[] p = line.split("\t", -1);
      if (p.length >= 3) m.put(p[0], new String[] { p[1], p[2] });
    }
    return m;
  }

  /** Decrypting one CAFD needs up to a few hundred MB for its XML: as many threads as there are processors, but only as the memory allows. */
  private static int threads() {
    long mb = Runtime.getRuntime().maxMemory() >> 20;
    return (int) Math.max(1, Math.min(Math.min(8, Runtime.getRuntime().availableProcessors()), mb / 450));
  }

  private void cafds(int limit, Set<String> filter) throws Exception {
    Files.createDirectories(outDir.toPath());
    Map<String, String[]> known = known();
    File[] files = Psdz.cafdFolder().listFiles();
    if (files == null) throw new IOException("can't list " + Psdz.cafdFolder());
    Arrays.sort(files);
    List<File> todo = new ArrayList<>();
    for (File f : files) {
      Matcher m = CAFD.matcher(f.getName());
      if (!m.matches()) continue;
      if (filter != null && !filter.contains(m.group(1).toLowerCase(Locale.ROOT)) && !filter.contains(f.getName().substring(5).toLowerCase(Locale.ROOT))) continue;
      String[] k = known.get(f.getName());
      if (k != null && (k[0].equals("keep") ? output(m).length() > 0
          : k[0].equals("skip") && !series.equals("ALL") && !Arrays.asList(k[1].split(",")).contains(series))) continue;
      if (limit > 0 && todo.size() >= limit) break;
      todo.add(f);
    }
    int n = Math.min(threads(), Math.max(1, todo.size()));
    if (todo.size() > 100) say("PROGRESS " + todo.size() + " CAFDs to decrypt on " + n + " threads");
    manifest = Files.newBufferedWriter(new File(outDir, "manifest.tsv").toPath(), Charset.defaultCharset(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    try {
      ThreadLocal<Transformer> tf = new ThreadLocal<>();
      ExecutorService ex = Executors.newFixedThreadPool(n);
      for (File f : todo) ex.execute(() -> cafd(f, tf, true));
      ex.shutdown();
      ex.awaitTermination(1, TimeUnit.DAYS);
      // too big to be read next to the others: one at a time
      for (File f : new ArrayList<>(outOfMemory)) cafd(f, tf, false);
    } finally {
      manifest.close();
    }
  }

  private File output(Matcher m) { return new File(outDir, "cafd_" + m.group(1).toUpperCase(Locale.ROOT) + "_" + m.group(2) + ".xml.gz"); }

  private void cafd(File f, ThreadLocal<Transformer> tf, boolean together) {
    Matcher m = CAFD.matcher(f.getName());
    if (!m.matches()) return;
    String status, note;
    try {
      Document doc = Psdz.decrypt(f);
      List<String> s = series(doc);
      note = String.join(",", s);
      status = "skip";
      if (series.equals("ALL") || s.contains(series)) {
        if (tf.get() == null) tf.set(Psdz.transformer());
        Psdz.write(doc, output(m), true, tf.get());
        status = "keep";
      }
    } catch (Throwable e) {
      if (together && outOfMemory(e)) { outOfMemory.add(f); return; }
      status = "err";
      note = Log.why(e).replaceAll("[\\r\\n\\t]", " ");
      say("ERR " + f.getName() + ": " + note);
    }
    record(f.getName(), status, note);
  }

  private static boolean outOfMemory(Throwable e) {
    for (Throwable c = e; c != null; c = c.getCause()) if (c instanceof OutOfMemoryError) return true;
    return false;
  }

  private synchronized void record(String name, String status, String note) {
    done++;
    if (status.equals("keep")) kept++;
    if (status.equals("err")) errors++;
    try {
      manifest.write(name + "\t" + status + "\t" + note + "\r\n");
      if (done % 100 == 0) manifest.flush();
    } catch (IOException e) {
      say("NOTE the manifest can't be written: " + e);
    }
    if (done % 100 == 0) say("PROGRESS " + done + " processed, " + kept + " kept, " + errors + " errors, " + seconds() + "s");
  }

  static NodeList named(Document doc, String name) {
    NodeList n = doc.getElementsByTagNameNS("*", name);
    return n.getLength() > 0 ? n : doc.getElementsByTagName(name);        // the document may or may not know its namespaces
  }

  /** every main series the CAFD serves (fpInfo/mainSeries) */
  private static List<String> series(Document doc) {
    List<String> out = new ArrayList<>();
    NodeList l = named(doc, "mainSeries");
    for (int i = 0; i < l.getLength(); i++) {
      String n = ((Element) l.item(i)).getAttribute("name");
      if (!n.isEmpty() && !out.contains(n)) out.add(n);
    }
    return out;
  }

  // ---------------------------------------------------------------- the FA-to-FP mapping

  /** Finds the newest FA-to-FP mapping of a main series (it labels FP criteria as option codes, type keys and dates). Null: PSdZData has none. */
  static Document mapping(String series, List<String> problems) throws Exception {
    File[] files = new File(Psdz.cafdFolder().getParentFile(), "fafp").listFiles();
    if (files == null) return null;
    Object lock = new Object();
    Document[] best = new Document[1];
    String[] version = { "" };
    ExecutorService ex = Executors.newFixedThreadPool(threads());
    for (File f : files) {
      Matcher m = MAPPING.matcher(f.getName());
      if (!m.matches()) continue;
      ex.execute(() -> {
        try {
          Document doc = Psdz.decrypt(f);
          NodeList h = named(doc, "sweHeader");
          if (h.getLength() == 0 || !((Element) h.item(0)).getAttribute("mainSeries").equals(series)) return;
          synchronized (lock) {
            if (m.group(1).compareTo(version[0]) > 0) { best[0] = doc; version[0] = m.group(1); }
          }
        } catch (Throwable e) {
          synchronized (lock) { problems.add(f.getName() + ": " + Log.why(e)); }
        }
      });
    }
    ex.shutdown();
    ex.awaitTermination(1, TimeUnit.HOURS);
    return best[0];
  }

  private void mapping(File out) throws Exception {
    List<String> problems = new ArrayList<>();
    Document doc = mapping(series, problems);
    for (String p : problems) say("NOTE fafp " + p);
    if (doc != null) {
      Psdz.write(doc, out, false, Psdz.transformer());
      say("PROGRESS fafp for " + series + " -> " + out);
    } else if (!problems.isEmpty()) {
      errors++;
      say("ERR no FAFP found for " + series + " (" + problems.size() + " decryption failures)");
    } else {
      say("NOTE no fafp found for " + series + " (option-code labels will be missing)");
    }
  }
}
