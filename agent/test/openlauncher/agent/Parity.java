package openlauncher.agent;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.xml.transform.stream.StreamSource;

/**
 * Maintainer check, needs an E-Sys: labels decrypted CAFDs with the old Nashorn agent (esys/agent.js) and with this one and compares every name,
 * comment and value label. Works in E-Sys 25.x and in 3.x, whose Java has Nashorn too.
 * <pre>Parity &lt;folder with cafd_*.xml.gz&gt; &lt;definitions folder&gt; &lt;repo root&gt; &lt;path of agent.js&gt; [every nth] [start]</pre>
 */
public final class Parity {
  static Caf read(File f) throws Exception {
    try (InputStream in = new GZIPInputStream(new BufferedInputStream(new FileInputStream(f), 65536), 65536)) {
      return Caf.MODEL.caf((Caf.MODEL instanceof Caf3.Model3 ? Caf3.XML : Caf25.XML).read(new StreamSource(in)));
    }
  }

  static List<String> names(Caf c) {
    List<String> o = new ArrayList<>();
    o.add("ecu " + c.ecu());
    for (Caf.Group g : c.groups()) {
      o.add("G " + g.address() + " " + g.name());
      int i = 0;
      for (Caf.Function f : g.functions()) {
        String at = g.address() + "#" + i++ + " " + f.start() + "-" + f.end() + "/" + f.mask();
        o.add("F " + at + " " + f.name() + " // " + f.comment() + " // " + (f.read() == null ? null : f.read().name()));
        for (Caf.Value p : f.values()) o.add("V " + at + " " + p.code() + " " + p.name());
      }
    }
    return o;
  }

  public static void main(String[] a) throws Exception {
    File[] all = new File(a[0]).listFiles((d, n) -> n.startsWith("cafd_") && n.endsWith(".xml.gz"));
    Arrays.sort(all);
    File defs = new File(a[1]), root = new File(a[2]), log = File.createTempFile("parity", ".log");
    int step = a.length > 4 ? Integer.parseInt(a[4]) : 1, from = a.length > 5 ? Integer.parseInt(a[5]) : 0;
    System.setProperty("ocm.launcher", "1");
    System.setProperty("ocm.defs", defs.getPath());
    System.setProperty("ocm.contrib", new File(root, "definitions").getPath());
    System.setProperty("ocm.agent", a[3]);
    System.setProperty("ocm.log", log.getPath());
    System.setProperty("ocm.feature.tools", "0");
    System.setProperty("ocm.feature.backup", "0");
    System.getProperties().put("ocm.daemonStarted", "true");
    ScriptEngine js = new ScriptEngineManager().getEngineByName("nashorn");
    js.eval("load('" + a[3].replace("\\", "/") + "'); function go(c) { java.lang.System.getProperties().get('ocm.applyCaf')(c); }");
    Names names = new Names(defs, new File(root, "definitions"), "G020", null);

    int n = 0, differ = 0, lines = 0;
    long tOld = 0, tNew = 0;
    for (int i = from; i < all.length; i += step) {
      Caf x, y;
      try { x = read(all[i]); y = read(all[i]); } catch (Exception e) { System.err.println("NOTE not a CAF1: " + all[i].getName() + " " + e); continue; }
      long t0 = System.nanoTime();
      ((javax.script.Invocable) js).invokeFunction("go", x.model());
      long t1 = System.nanoTime();
      names.label(y);
      long t2 = System.nanoTime();
      tOld += t1 - t0;
      tNew += t2 - t1;
      List<String> p = names(x), q = names(y);
      n++;
      lines += p.size();
      if (!p.equals(q)) {
        differ++;
        int shown = 0;
        for (int k = 0; k < Math.max(p.size(), q.size()) && shown < 3 && differ < 15; k++) {
          String u = k < p.size() ? p.get(k) : "-", v = k < q.size() ? q.get(k) : "-";
          if (!u.equals(v)) { System.err.println("ERR " + all[i].getName() + "\nERR   old " + u + "\nERR   new " + v); shown++; }
        }
      }
      if (n % 200 == 0) System.err.println("PROGRESS " + n + " compared, " + differ + " differ");
    }
    System.err.println(String.format("DONE %d CAFDs, %d names compared, %d CAFDs differ | old %.1f s (%.0f ms each), new %.1f s (%.1f ms each)", n, lines, differ, tOld / 1e9,
        tOld / 1e6 / Math.max(1, n), tNew / 1e9, tNew / 1e6 / Math.max(1, n)));
    System.exit(differ == 0 ? 0 : 1);
  }
}
