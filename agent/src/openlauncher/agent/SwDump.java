package openlauncher.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

/**
 * Maintainer tool for data/sw_names.tsv.gz ({@link SwNames}): {@code OpenLauncher.exe esys run SwDump <file>}. Users get the finished table and never run
 * this. Reads the names from every KIS knowledge base of the PSdZData (the Lite one has them too), read-only.
 */
public final class SwDump {
  private SwDump() { }

  public static void main(String[] a) throws Exception {
    Psdz.API.start();
    File root = new File(Psdz.API.root(), "psdzdata"), out = new File(a[0]);
    Map<String, Map<String, Integer>> names = new TreeMap<>();              // number -> name -> in how many knowledge bases
    int[] bases = new int[1];
    FaDump.eachKis(root, (dir, c) -> {
      Map<String, String> here = new TreeMap<>();
      try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT SGBM_NR, BESCHREIBUNG FROM KIS.TECHNISCHEEINHEIT")) {
        while (r.next()) {
          String number = r.getString(1), name = r.getString(2);
          if (number != null && name != null && !(name = name.replaceAll("[\\s\u00a0]+", " ").trim()).isEmpty()) here.put(Text.pad(number, 8), name);
        }
      }
      here.forEach((n, t) -> names.computeIfAbsent(n, k -> new TreeMap<>()).merge(t, 1, Integer::sum));
      bases[0]++;
      Decrypt.say("PROGRESS KIS " + dir.getName() + ": " + here.size() + " numbers");
    });
    int several = 0;
    try (PrintWriter w = new PrintWriter(new OutputStreamWriter(new GZIPOutputStream(new FileOutputStream(out)), StandardCharsets.UTF_8))) {
      w.print("# BMW's names of hardware and software parts by SGBM number, from KIS (" + FaDump.version(root) + ", " + bases[0] + " knowledge bases). Made by SwDump.\n");
      for (Map.Entry<String, Map<String, Integer>> e : names.entrySet()) {
        // a few numbers mean another part in another series: all of its names then, the more common one first
        List<String> l = new ArrayList<>(e.getValue().keySet());
        l.sort((x, y) -> e.getValue().get(y) - e.getValue().get(x));
        if (l.size() > 1) several++;
        w.print(e.getKey() + "\t" + String.join(" / ", l) + "\n");
      }
    }
    Decrypt.say("DONE " + names.size() + " numbers, " + several + " with several names, " + out.length() / 1024 + " KB in " + out);
    System.exit(0);
  }
}
