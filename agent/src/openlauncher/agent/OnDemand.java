package openlauncher.agent;

import com.bmw.esys.domain.jaxb.caf1.Caf1;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;
import javax.xml.namespace.QName;
import org.w3c.dom.Document;

/**
 * Definitions on demand: a CAFD opened without a definition file is labelled in the background by the same code as "Build definitions"
 * ({@code OpenLauncher.exe runtime-defs}). Nothing is sent anywhere; the files stay in the workspace.
 */
final class OnDemand {
  private final File exe, runtimeDir;
  /** tag -> pending | done | failed */
  private final Map<String, String> state = new ConcurrentHashMap<>();
  private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "OpenLauncher-Definitions");
    t.setDaemon(true);
    return t;
  });
  /** called when a definition was built */
  volatile Runnable built = () -> { };

  OnDemand(File exe, File runtimeDir) {
    this.exe = exe;
    this.runtimeDir = runtimeDir;
  }

  boolean pending(String tag) { return "pending".equals(state.get(tag)); }

  File cafFile(Labeller.Id id) {
    return new File(runtimeDir, "cafd_" + id.cafd + "_" + id.version + ".xml.gz");
  }

  private static final Jaxb<Caf1> CAF = new Jaxb<>(Caf1.class, new QName("http://bmw.com/2005/psdz.data.caf", "caf"));

  /** Builds the definition of a CAFD that was just opened and has no names yet. */
  void cafd(Labeller.Id id, Caf1 caf) {
    String tag = id.tag();
    if (state.putIfAbsent(tag, "pending") != null) return;
    File out = cafFile(id), source = null;
    if (!out.exists()) {
      try { source = Psdz.cafdFile(id); } catch (Throwable e) { /* saved from memory below */ }
      if (source == null || !source.isFile()) {
        // not in PSdZData (opened from somewhere else): save it as E-Sys loaded it, now, before anything is renamed
        try {
          Psdz.writeFile(out, o -> {
            GZIPOutputStream z = new GZIPOutputStream(o, 32768);
            CAF.write(caf, z, false);
            z.finish();
          });
          source = null;
        } catch (Throwable e) {
          state.put(tag, "failed");
          Log.log("Could not save " + tag + " for labelling: " + Log.why(e));
          return;
        }
      }
    }
    File from = source;
    Log.log("Building the definition for " + tag + " in the background");
    worker.execute(() -> {
      long t0 = System.nanoTime();
      String problem = null;
      try {
        if (!out.exists()) Psdz.write(Psdz.decrypt(from), out, true, Psdz.transformer());
        int rc = run(out.getAbsolutePath());
        if (rc != 0) problem = "exit " + rc + ", see runtime_defs.log";
      } catch (Throwable e) {
        problem = Log.why(e);
      }
      finish(tag, "the definition for " + tag, t0, problem);
    });
  }

  /**
   * The vehicle profile of a car whose main series has no FP definition yet: decrypts the FA-to-FP mapping of the user's PSdZData with the PsdZ of this
   * E-Sys, then has OpenLauncher label its criteria.
   */
  void profile(String mainSeries, Names names) {
    if (state.putIfAbsent("FP_" + mainSeries, "pending") != null) return;
    Log.log("Building the vehicle profile labels for main series " + mainSeries + " in the background");
    worker.execute(() -> {
      long t0 = System.nanoTime();
      String problem = null;
      File mapping = new File(runtimeDir, "fafp_" + mainSeries + ".xml");
      try {
        List<String> cmd = new ArrayList<>(Arrays.asList("--prepare", "--series", mainSeries));
        List<String> problems = new ArrayList<>();
        Document doc = Decrypt.mapping(mainSeries, problems);
        for (String p : problems) Log.log("FA-to-FP mapping " + p);
        if (doc != null) {
          Psdz.write(doc, mapping, false, Psdz.transformer());
          cmd.addAll(Arrays.asList("--mapping", mapping.getPath()));
        }
        int rc = run(cmd.toArray(new String[0]));
        if (rc != 0) problem = "exit " + rc + ", see runtime_defs.log";
        else if (names.profileFile(mainSeries) == null) problem = "no labels for this series, see runtime_defs.log";
      } catch (Throwable e) {
        problem = Log.why(e);
      }
      finish("FP_" + mainSeries, "the vehicle profile labels for " + mainSeries, t0, problem);
    });
  }

  private void finish(String tag, String what, long t0, String problem) {
    state.put(tag, problem == null ? "done" : "failed");
    String s = String.format(Locale.ROOT, "%.1fs", (System.nanoTime() - t0) / 1e9);
    Log.log((problem == null ? "Built " + what : "Building failed: " + what) + " (" + s + (problem == null ? "" : ", " + problem) + ")");
    if (problem == null) built.run();
  }

  /** {@code OpenLauncher.exe runtime-defs <args>}; its output goes to runtime_defs.log. */
  int run(String... args) throws Exception {
    List<String> cmd = new ArrayList<>(Arrays.asList(exe.getPath(), "runtime-defs"));
    cmd.addAll(Arrays.asList(args));
    ProcessBuilder pb = new ProcessBuilder(cmd);
    pb.redirectErrorStream(true);
    pb.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(Log.dir(), "runtime_defs.log")));
    return pb.start().waitFor();
  }

  /** The definition file of a CAFD version, built now if needed; for tools that need one without opening the CAFD (not on Swing's thread). */
  void buildNow(Labeller.Id id) throws Exception {
    File out = cafFile(id);
    if (!out.exists()) {
      File src = Psdz.cafdFile(id);
      if (!src.isFile()) throw new java.io.FileNotFoundException("not in your PSdZData: " + src);
      Psdz.write(Psdz.decrypt(src), out, true, Psdz.transformer());
    }
    int rc = run(out.getAbsolutePath());
    if (rc != 0) throw new java.io.IOException("exit " + rc + ", see runtime_defs.log");
  }
}
