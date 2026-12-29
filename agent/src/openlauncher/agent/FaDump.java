package openlauncher.agent;

import java.io.File;
import java.io.PrintWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Maintainer tool for the FA / VO Helper's tables (ocm/fa_tables.py): {@code OpenLauncher.exe esys run FaDump <outDir>}. Users get the finished tables in
 * data/fa and never run this. Writes:
 * <pre>
 *   fafp_codes.tsv   main series, selector, code: every code the newest FA-to-FP mapping of each main series knows
 *                    (W = option / SALAPA, H = E-word, K = HO-word, T = type key)
 *   kis_GROUP.tsv    per KIS knowledge base (psdzdata/kiswb/GROUP): type keys and their characteristics, option classes per type key and option
 *                    availability windows (read-only, through PSdZData's own kis.jar)
 *   psdzdata.txt     the PSdZData version the dump was made from
 * </pre>
 */
public final class FaDump {
  private FaDump() { }

  private static File out;

  private static PrintWriter writer(String name) throws Exception { return new PrintWriter(new File(out, name), "UTF-8"); }

  public static void main(String[] a) throws Exception {
    out = new File(a[0]);
    out.mkdirs();
    Psdz.API.start();
    File root = new File(Psdz.API.root(), "psdzdata");
    try (PrintWriter w = writer("psdzdata.txt")) { w.println(version(root)); }
    mappings(new File(new File(root, "swe"), "fafp"));
    knowledgeBases(root);
    Decrypt.say("DONE FA Helper dump in " + out);
    System.exit(0);
  }

  /** "PSdZData 4.62.21 Lite", from the name of its .ver file */
  static String version(File root) {
    String version = "unknown";
    String[] names = root.list();
    for (String n : names == null ? new String[0] : names) if (n.toLowerCase(java.util.Locale.ROOT).endsWith(".ver")) version = n.substring(0, n.length() - 4);
    return version;
  }

  private static void mappings(File dir) throws Exception {
    Pattern name = Pattern.compile("(?i)fafp_[0-9a-f]{8}\\.fap\\.(\\d{3}_\\d{3}_\\d{3})");
    Map<String, String> version = new TreeMap<>();
    Map<String, Document> best = new TreeMap<>();
    File[] files = dir.listFiles();
    for (File f : files == null ? new File[0] : files) {
      Matcher m = name.matcher(f.getName());
      if (!m.matches()) continue;
      try {
        Document doc = Psdz.decrypt(f);
        NodeList h = Decrypt.named(doc, "sweHeader");
        String ms = h.getLength() == 0 ? "" : ((Element) h.item(0)).getAttribute("mainSeries");
        if (ms.isEmpty() || (version.containsKey(ms) && m.group(1).compareTo(version.get(ms)) <= 0)) continue;
        version.put(ms, m.group(1));
        best.put(ms, doc);
      } catch (Exception e) {
        Decrypt.say("NOTE fafp " + f.getName() + ": " + Log.why(e));
      }
    }
    int n = 0;
    try (PrintWriter w = writer("fafp_codes.tsv")) {
      w.println("series\tselector\tcode\tfafp_version");
      for (Map.Entry<String, Document> e : best.entrySet()) {
        Set<String> seen = new HashSet<>();
        NodeList l = Decrypt.named(e.getValue(), "faElement");
        for (int i = 0; i < l.getLength(); i++) {
          String sel = ((Element) l.item(i)).getAttribute("selector"), code = ((Element) l.item(i)).getAttribute("code");
          if (code.isEmpty() || !sel.matches("[WHKT]") || !seen.add(sel + code)) continue;
          w.println(e.getKey() + "\t" + sel + "\t" + code + "\t" + version.get(e.getKey()));
          n++;
        }
      }
    }
    Decrypt.say("PROGRESS fafp: " + best.size() + " main series, " + n + " codes");
  }

  private static int rows(Connection c, PrintWriter w, String kind, String between, String sql) throws SQLException {
    int n = 0;
    try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
      while (r.next()) {
        StringBuilder sb = new StringBuilder(kind).append('\t');
        for (int i = 1; i <= r.getMetaData().getColumnCount(); i++) {
          String v = r.getString(i);
          sb.append(i > 1 ? between : "").append(v == null ? "" : v.replaceAll("[\\t\\r\\n]+", " "));
        }
        w.println(sb);
        n++;
      }
    }
    return n;
  }

  interface Kis { void read(File dir, Connection c) throws Exception; }

  /** Opens every KIS knowledge base of a PSdZData folder, read-only, one after the other. */
  static void eachKis(File root, Kis kis) throws Exception {
    URL jar = new File(new File(root, "extLibs"), "kis.jar").toURI().toURL();
    try (URLClassLoader l = new URLClassLoader(new URL[] { jar }, ClassLoader.getSystemClassLoader().getParent())) {
      Driver driver = (Driver) l.loadClass("org.hsqldb.jdbc.JDBCDriver").getDeclaredConstructor().newInstance();
      File[] dirs = new File(root, "kiswb").listFiles();
      for (File dir : dirs == null ? new File[0] : dirs) {
        if (!new File(dir, "KIS.script").exists()) continue;
        Properties p = new Properties();
        p.setProperty("user", "SA");
        p.setProperty("password", "");
        String url = "jdbc:hsqldb:file:" + new File(dir, "KIS").getPath().replace('\\', '/') + ";readonly=true;ifexists=true;shutdown=true";
        // shutdown=true closes the read-only database with the connection
        try (Connection c = driver.connect(url, p)) {
          kis.read(dir, c);
        } catch (Exception e) {
          Decrypt.say("NOTE KIS " + dir.getName() + ": " + e);
        }
      }
    }
  }

  private static void knowledgeBases(File root) throws Exception {
    eachKis(root, (dir, c) -> {
      try (PrintWriter w = writer("kis_" + dir.getName() + ".tsv")) {
        w.println("# KIS " + dir.getName());
        int v = rows(c, w, "version", ".", "SELECT VERSION_MAJOR, VERSION_MINOR, VERSION_PATCH FROM KIS.INFORMATIONWISSENSBASIS");
        int t = rows(c, w, "type", "\t", "SELECT NAME, TYPMERKMALE, BESCHREIBUNG FROM KIS.FAHRZEUGTYP");
        int k = rows(c, w, "class", "\t", "SELECT f.NAME, s.SALAPA, s.AST_KLASSE FROM KIS.SALAPA s JOIN KIS.FAHRZEUGTYP f ON f.ID = s.FAHRZEUGTYP_ID");
        int d = rows(c, w, "window", "\t", "SELECT f.NAME, t.SALAPA, t.VBA_VON, t.VBA_BIS FROM KIS.TYPINHALT_VBA t JOIN KIS.FAHRZEUGTYP f ON f.ID = t.FAHRZEUGTYP_ID");
        int e = rows(c, w, "ekw", "\t", "SELECT EKW_WORT, MAPPING_ART, MAPPING FROM KIS.EKWMAPPING");
        Decrypt.say("PROGRESS KIS " + dir.getName() + ": version rows " + v + ", type keys " + t + ", class rows " + k + ", windows " + d + ", E/K-word mappings " + e);
      }
    });
  }
}
