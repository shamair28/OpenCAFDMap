package openlauncher.agent;

import com.bmw.esys.domain.jaxb.caf1.Caf1;
import com.bmw.esys.domain.jaxb.fp.TCategory;
import com.bmw.esys.domain.jaxb.fp.TFzgProfil;
import java.io.File;
import java.lang.ref.SoftReference;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

/** Finds the names for a CAFD or vehicle profile E-Sys has open, puts them on it, and asks {@link OnDemand} for definitions that don't exist yet. */
final class Names {
  final File defs;
  final File contributed;
  final String series;
  final OnDemand onDemand;

  Names(File defs, File contributed, String series, OnDemand onDemand) {
    this.defs = defs;
    this.contributed = contributed;
    this.series = series;
    this.onDemand = onDemand;
  }

  // ---------------------------------------------------------------- definition files

  private volatile Map<String, File> contribIndex;
  private static final Pattern CONTRIB = Pattern.compile("CAFD_[0-9A-F]{8}(_\\d{3}_\\d{3}_\\d{3})?\\.XML");

  private Map<String, File> contribIndex() {
    Map<String, File> x = contribIndex;
    if (x != null) return x;
    x = new HashMap<>();
    if (contributed != null) index(contributed, x);
    return contribIndex = x;
  }

  private static void index(File dir, Map<String, File> into) {
    File[] kids = dir.listFiles();
    if (kids == null) return;
    for (File k : kids) {
      String n = k.getName().toUpperCase(Locale.ROOT);
      if (n.endsWith(".XML")) { if (CONTRIB.matcher(n).matches()) into.putIfAbsent(n, k); }
      else if (!n.endsWith(".GZ") && k.isDirectory()) index(k, into);
    }
  }

  File ownFile(Labeller.Id id) { return new File(defs, id.tag() + ".xml"); }

  /**
   * The definition for a CAFD version: the one built from the user's PSdZData (workspace\definitions\SERIES), else a contributed file in the repo's
   * definitions folder for people whose PSdZData lacks the version (the exact version first, then a versionless one). Null: none.
   */
  File file(Labeller.Id id) {
    File f = ownFile(id);
    if (f.exists()) return f;
    Map<String, File> c = contribIndex();
    File x = c.get((id.tag() + ".xml").toUpperCase(Locale.ROOT));
    return x != null ? x : c.get("CAFD_" + id.cafd + ".XML");
  }

  private static String stamp(File f) { return f == null ? "" : f.getPath() + "|" + f.lastModified(); }

  /** what was read, for as long as E-Sys has memory to spare */
  private final Map<String, SoftReference<Def>> definitions = new ConcurrentHashMap<>();
  private final Map<String, SoftReference<Pack>> packs = new ConcurrentHashMap<>();

  Def load(File f) throws Exception {
    if (f == null) return null;
    String key = stamp(f);
    SoftReference<Def> r = definitions.get(key);
    Def d = r == null ? null : r.get();
    if (d == null) definitions.put(key, new SoftReference<>(d = Def.load(f)));
    return d;
  }

  Pack pack(String cafId) {
    SoftReference<Pack> r = packs.get(cafId);
    Pack p = r == null ? null : r.get();
    if (p != null || contributed == null) return p;
    try {
      p = Pack.load(new File(contributed, "untrimmed"), cafId);
    } catch (Exception e) {
      Log.log("Error reading untrimmed names for CAFD_" + cafId + ": " + e);
    }
    if (p != null) packs.put(cafId, new SoftReference<>(p));
    return p;
  }

  // ---------------------------------------------------------------- CAFDs

  /** what was done to a CAFD E-Sys has open */
  private static final class State {
    Labeller.Original original;
    volatile String stamp;
  }

  private final Map<Caf1, State> cafs = Collections.synchronizedMap(new WeakHashMap<>());

  /** Does this CAFD need (new) names? Cheap; called from the background. */
  boolean stale(Caf1 caf) {
    State s = cafs.get(caf);
    return s == null || !stamp(file(Labeller.Id.of(caf))).equals(s.stamp);
  }

  /** Reads what labelling will need, so Swing's thread doesn't have to. */
  void prepare(Caf1 caf) {
    try { load(file(Labeller.Id.of(caf))); } catch (Exception e) { /* label() reports it */ }
  }

  /** @return false when it already has the current names */
  boolean label(Caf1 caf) {
    Labeller.Id id = Labeller.Id.of(caf);
    File f = file(id);
    String stamp = stamp(f);
    State s = cafs.get(caf);
    if (s != null && stamp.equals(s.stamp)) return false;
    if (s == null) {
      s = new State();
      s.original = new Labeller.Original(caf);
      cafs.put(caf, s);
      if (onDemand != null && !ownFile(id).exists()) onDemand.cafd(id, caf);
    } else if (s.original.fits(caf)) {
      s.original.restore(caf);
    }
    s.stamp = stamp;

    Def def = null;
    try {
      def = load(f);
    } catch (Exception e) {
      Log.log("Error loading XML definition for CAFD_" + id.cafd + ": " + e);
    }
    Labeller.Stats st = Labeller.label(caf, id, def, pack(id.cafd));
    if (def != null) {
      Log.log("Labelled " + id + st);
    } else {
      boolean building = onDemand != null && onDemand.pending(id.tag());
      if (st.untrimmed > 0) Log.log("Labelled " + id + " from untrimmed names only" + st + (building ? "; full labels follow once its definition is built" : ""));
      else Log.log("No definition for " + id + (building ? "; full labels follow once its definition is built" : ": press Build definitions, or see runtime_defs.log"));
    }
    return true;
  }

  // ---------------------------------------------------------------- the vehicle profile (FP)

  private final Map<TFzgProfil, String> profiles = Collections.synchronizedMap(new WeakHashMap<>());

  private String mainSeries(TFzgProfil fp) {
    return fp.getHeader() == null || Text.blank(fp.getHeader().getMainSeries()) ? series : fp.getHeader().getMainSeries();
  }

  /** FP_SERIES.xml in the configured series' folder, or in that main series' own folder, where an FP of another series is built on demand. */
  File profileFile(String mainSeries) {
    File f = new File(defs, "FP_" + mainSeries + ".xml");
    if (f.exists()) return f;
    File g = new File(new File(defs.getParentFile(), mainSeries), "FP_" + mainSeries + ".xml");
    return g.exists() ? g : null;
  }

  boolean stale(TFzgProfil fp) {
    return !stamp(profileFile(mainSeries(fp))).equals(profiles.get(fp));
  }

  boolean label(TFzgProfil fp) {
    String ms = mainSeries(fp);
    File f = profileFile(ms);
    if (f == null && onDemand != null) onDemand.profile(ms, this);
    if (stamp(f).equals(profiles.get(fp))) return false;
    profiles.put(fp, stamp(f));
    if (fp.getStandardFP() == null || fp.getStandardFP().getCat() == null) return false;
    Map<Integer, String> cats = new HashMap<>();
    Map<Long, String> crits = new HashMap<>();
    if (f != null) {
      try {
        Def.parse(f, new DefaultHandler() {
          private int cat = -1;

          @Override public void startElement(String uri, String local, String tag, Attributes a) {
            if (tag.equals("Category")) {
              cat = Text.number(a.getValue("val"));
              cats.put(cat, Def.text(a, "name"));
            } else if (tag.equals("Crit") && !Text.blank(a.getValue("name"))) {
              crits.put(((long) cat << 32) | Text.number(a.getValue("val")), a.getValue("name"));
            }
          }
        });
      } catch (Exception e) {
        Log.log("Error loading FP XML definition: " + e);
      }
    }
    int nc = 0, nk = 0;
    for (TCategory c : fp.getStandardFP().getCat()) {
      String n = cats.get((int) c.getVal());
      if (!Text.blank(n)) { c.setName(n); c.setNameEN(n); nc++; }
      if (c.getCrit() == null) continue;
      for (TCategory.Crit k : c.getCrit()) {
        String v = crits.get(((long) c.getVal() << 32) | k.getVal());
        if (v != null) { k.setName(v); k.setNameEN(v); nk++; }
      }
    }
    Log.log("Labelled FP " + ms + " (categories=" + nc + ", criteria=" + nk + ")");
    return true;
  }
}
