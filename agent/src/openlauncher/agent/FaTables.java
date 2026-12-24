package openlauncher.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;

/** The shipped vehicle order tables (data\fa\, made by ocm/fa_tables.py) and the checks of an FA against them. */
final class FaTables {
  static final class TypeKey {
    String key, series, model, body, market, drive, engine, group, list, sources;
    List<String> main;

    /** ISTA has a full option list for it; otherwise only KIS class lists */
    boolean ista() { return sources.contains("I"); }

    String describe() {
      List<String> p = new ArrayList<>();
      for (String s : new String[] { series, model, body, market, drive, engine }) if (!s.isEmpty()) p.add(s);
      return String.join(" · ", p);
    }
  }

  static final class ClassOf {
    String group, name;
    boolean strict;
  }

  static final class Option {
    String kind, title;
    final List<ClassOf> classes = new ArrayList<>();
  }

  /** when a type key's option is offered: flag, and the months (YYYYMM, "" = open) */
  static final class Offer {
    String flag, from, to;

    boolean in(String ym) { return ym.isEmpty() || ((from.isEmpty() || from.compareTo(ym) <= 0) && (to.isEmpty() || ym.compareTo(to) <= 0)); }
  }

  final Map<String, TypeKey> types = new LinkedHashMap<>();
  final Map<String, Option> options = new LinkedHashMap<>();
  /** main series -> SA | HO | E -> codes */
  final Map<String, Map<String, List<String>>> series = new HashMap<>();
  private final Map<String, Map<String, List<Offer>>> lists = new HashMap<>();
  private final File dir;

  private static BufferedReader open(File f) throws IOException {
    BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(new FileInputStream(f), 65536), StandardCharsets.UTF_8), 65536);
    r.readLine();                                       // the header
    return r;
  }

  private static List<String> split(String s, String by) {
    return s.isEmpty() ? Collections.emptyList() : Arrays.asList(s.split(by));
  }

  FaTables(File dir) throws IOException {
    this.dir = dir;
    String line;
    try (BufferedReader r = open(new File(dir, "typekeys.tsv.gz"))) {
      while ((line = r.readLine()) != null) {
        String[] f = Arrays.copyOf(line.split("\t", -1), 11);
        for (int i = 0; i < f.length; i++) if (f[i] == null) f[i] = "";
        TypeKey t = new TypeKey();
        t.key = f[0]; t.main = split(f[1], ","); t.series = f[2]; t.model = f[3]; t.body = f[4]; t.market = f[5]; t.drive = f[6]; t.engine = f[7];
        t.group = f[8]; t.list = f[9]; t.sources = f[10];
        types.put(t.key, t);
      }
    }
    try (BufferedReader r = open(new File(dir, "codes.tsv.gz"))) {
      while ((line = r.readLine()) != null) {
        String[] c = line.split("\t", -1);
        Option o = new Option();
        o.kind = c.length > 1 ? c[1] : "";
        o.title = c.length > 2 ? c[2] : "";
        for (String x : split(c.length > 3 ? c[3] : "", ",")) {
          String[] p = x.split(":");
          ClassOf k = new ClassOf();
          k.group = p[0];
          k.name = p.length > 1 ? p[1] : "";
          k.strict = !(p.length > 2 && p[2].equals("soft"));
          o.classes.add(k);
        }
        options.put(c[0], o);
      }
    }
    try (BufferedReader r = open(new File(dir, "series.tsv.gz"))) {
      while ((line = r.readLine()) != null) {
        String[] s = line.split("\t", -1);
        series.computeIfAbsent(s[0], k -> new HashMap<>()).put(s[1], split(s.length > 2 ? s[2] : "", " "));
      }
    }
    Log.log("FA Helper: tables loaded (" + types.size() + " type keys, " + options.size() + " codes)");
  }

  List<String> known(String mainSeries, String kind) {
    Map<String, List<String>> s = series.get(mainSeries);
    return s == null ? Collections.emptyList() : s.getOrDefault(kind, Collections.emptyList());
  }

  /** The option list of a type key: code -> when it's offered. Null: it has none. (Lists are stored in id order: stop after the id.) */
  Map<String, List<Offer>> offers(TypeKey t) throws IOException {
    if (t == null || t.list.isEmpty()) return null;
    Map<String, List<Offer>> out = lists.get(t.list);
    if (out != null) return out;
    out = new TreeMap<>();
    int want = Text.number(t.list);
    try (BufferedReader r = open(new File(dir, "options.tsv.gz"))) {
      String line;
      while ((line = r.readLine()) != null) {
        int n = Text.number(line.substring(0, line.indexOf('\t')));
        if (n < want) continue;
        if (n > want) break;
        String[] f = Arrays.copyOf(line.split("\t", -1), 5);
        Offer o = new Offer();
        o.flag = f[2];
        o.from = f[3] == null ? "" : f[3];
        o.to = f[4] == null ? "" : f[4];
        out.computeIfAbsent(f[1], k -> new ArrayList<>()).add(o);
      }
    }
    lists.put(t.list, out);
    return out;
  }

  // ---------------------------------------------------------------- the checks (tables only; fast, run on every change)

  /** what the user edits */
  static final class Order {
    String series = "", typeKey = "", timeCriteria = "";
    TreeSet<String> sa = new TreeSet<>(), ho = new TreeSet<>(), e = new TreeSet<>();

    /** from what E-Sys's vehicle order holds; anything may be null, the lists come without types from E-Sys 3.x */
    static Order of(String series, String typeKey, String timeCriteria, List<?> sa, List<?> ho, List<?> e) {
      Order o = new Order();
      if (series != null) o.series = series;
      if (typeKey != null) o.typeKey = typeKey;
      if (timeCriteria != null) o.timeCriteria = timeCriteria;
      if (sa != null) for (Object c : sa) o.sa.add(String.valueOf(c).trim());
      if (ho != null) for (Object c : ho) o.ho.add(String.valueOf(c).trim());
      if (e != null) for (Object c : e) o.e.add(String.valueOf(c).trim());
      return o;
    }

    Order copy() {
      Order o = new Order();
      o.series = series; o.typeKey = typeKey; o.timeCriteria = timeCriteria;
      o.sa = new TreeSet<>(sa); o.ho = new TreeSet<>(ho); o.e = new TreeSet<>(e);
      return o;
    }

    TreeSet<String> codes(String kind) { return kind.equals("sa") ? sa : kind.equals("ho") ? ho : e; }

    /** time criteria MMYY -> YYYYMM, or "" */
    String month() {
      if (!timeCriteria.matches("\\d{4}")) return "";
      return (Integer.parseInt(timeCriteria.substring(2)) < 80 ? "20" : "19") + timeCriteria.substring(2) + timeCriteria.substring(0, 2);
    }
  }

  enum Level { INFO, OK, WARN, BAD }

  static final class Finding {
    final Level level;
    final String text;

    Finding(Level level, String text) { this.level = level; this.text = text; }
  }

  static final class Result {
    final List<Finding> items = new ArrayList<>();
    /** per code: the worst finding */
    final Map<String, Finding> codes = new TreeMap<>();

    void mark(String code, Level level, String note) {
      Finding f = codes.get(code);
      if (f == null || level.compareTo(f.level) > 0) codes.put(code, new Finding(level, note));
    }

    void add(Level level, String text) { items.add(new Finding(level, text)); }

    int count(Level level) {
      int n = 0;
      for (Finding f : codes.values()) if (f.level == level) n++;
      return n;
    }
  }

  static String month(String ym) { return ym.length() < 6 ? "…" : ym.substring(4, 6) + "/" + ym.substring(0, 4); }

  Result check(Order st) throws IOException {
    Result r = new Result();
    TypeKey t = types.get(st.typeKey);
    String ym = st.month();
    if (st.typeKey.isEmpty()) {
      r.add(Level.WARN, "No type key in the FA.");
    } else if (t == null) {
      r.add(Level.BAD, "Type key " + st.typeKey + " isn't in Open CAFD Map's tables (not a known BMW type key, or newer than the tables: Check for updates).");
    } else {
      r.add(Level.OK, "Type key " + st.typeKey + ": " + t.describe() + (t.main.isEmpty() ? "" : "  (main series " + String.join(", ", t.main) + ")"));
      if (!st.series.isEmpty() && !t.main.isEmpty() && !t.main.contains(st.series))
        r.add(Level.WARN, "The FA says main series " + st.series + ", but type key " + st.typeKey + " belongs to " + String.join(", ", t.main) + ".");
    }
    if (ym.isEmpty()) r.add(Level.WARN, "No build date (time criteria, MMYY) in the FA.");

    Map<String, List<Offer>> offers = offers(t);
    boolean ista = t != null && t.ista();
    // build date against the type key's production run (its standard options' windows)
    if (offers != null && ista && !ym.isEmpty()) {
      String first = "", last = "";
      for (List<Offer> l : offers.values()) {
        for (Offer o : l) {
          if (!o.flag.equals("S")) continue;
          if (!o.from.isEmpty() && (first.isEmpty() || o.from.compareTo(first) < 0)) first = o.from;
          if (!o.to.isEmpty() && o.to.compareTo(last) > 0) last = o.to;
        }
      }
      if ((!first.isEmpty() && ym.compareTo(first) < 0) || (!last.isEmpty() && ym.compareTo(last) > 0))
        r.add(Level.WARN, "Build date " + month(ym) + " is outside " + st.typeKey + "'s production (" + month(first) + "–" + month(last) + ").");
    }
    List<String> knownSa = known(st.series, "SA");
    for (String code : st.sa) {
      Option c = options.get(code);
      List<Offer> rows = offers == null ? null : offers.get(code);
      if (c == null && rows == null && !knownSa.contains(code)) { r.mark(code, Level.BAD, "unknown option code"); continue; }
      if (offers == null) continue;
      if (ista) {
        if (rows == null) { r.mark(code, Level.BAD, "not offered for " + st.typeKey); continue; }
        if (!ym.isEmpty() && rows.stream().noneMatch(o -> o.in(ym))) {
          List<String> w = new ArrayList<>();
          for (Offer o : rows) w.add(month(o.from) + "–" + month(o.to));
          r.mark(code, Level.WARN, "not available in " + month(ym) + " (" + String.join(", ", w) + ")");
        }
      } else {
        // KIS lists: class lists say which options of a class the type key allows; windows say when
        for (ClassOf k : c == null ? Collections.<ClassOf>emptyList() : c.classes) {
          if (!k.group.equals(t.group)) continue;
          List<String> allowed = new ArrayList<>();
          for (Map.Entry<String, List<Offer>> o : offers.entrySet()) {
            Option x = options.get(o.getKey());
            if (x != null && o.getValue().stream().anyMatch(y -> y.flag.equals("C")) && x.classes.stream().anyMatch(y -> y.group.equals(t.group) && y.name.equals(k.name)))
              allowed.add(o.getKey());
          }
          if (!allowed.isEmpty() && !allowed.contains(code))
            r.mark(code, Level.BAD, "not allowed for " + st.typeKey + " (" + k.name + ": " + String.join(", ", allowed) + ")");
        }
        boolean window = false, in = false;
        for (Offer o : rows == null ? Collections.<Offer>emptyList() : rows) if (o.flag.equals("V")) { window = true; in |= o.in(ym); }
        if (!ym.isEmpty() && window && !in) r.mark(code, Level.WARN, "not available in " + month(ym));
      }
    }
    conflicts(st, t, r);
    if (offers != null && ista) {
      List<String> missing = new ArrayList<>();
      for (Map.Entry<String, List<Offer>> o : offers.entrySet())
        if (!st.sa.contains(o.getKey()) && o.getValue().stream().anyMatch(x -> x.flag.equals("S") && x.in(ym))) missing.add(o.getKey());
      if (!missing.isEmpty()) r.add(Level.INFO, "Standard for " + st.typeKey + " but not in the FA: " + String.join(" ", missing) + ".");
    } else if (t != null && !ista) {
      r.add(Level.INFO, "Only KIS class lists for " + st.typeKey + ": options outside those classes can't be checked against the type key.");
    }
    for (String kind : new String[] { "ho", "e" }) {
      List<String> list = known(st.series, kind.equals("ho") ? "HO" : "E");
      for (String w : st.codes(kind))
        if (!list.isEmpty() && !list.contains(w) && !options.containsKey(w)) r.mark(w, Level.WARN, "not a known " + (kind.equals("ho") ? "HO" : "E") + "-word for " + st.series);
    }
    int bad = r.count(Level.BAD), warn = r.count(Level.WARN), at = Math.min(1, r.items.size());
    if (bad > 0 || warn > 0) r.items.add(at, new Finding(bad > 0 ? Level.BAD : Level.WARN, bad + " problem(s), " + warn + " warning(s) in the codes (marked in the lists)."));
    else if (t != null) r.items.add(at, new Finding(Level.OK, "All codes fit " + st.typeKey + (ym.isEmpty() ? "" : " in " + month(ym)) + "."));
    return r;
  }

  /** two options from one class (one transmission, one HiFi, ...) of this type key's KIS group */
  private void conflicts(Order st, TypeKey t, Result r) {
    Map<String, List<String>> byClass = new LinkedHashMap<>();
    Map<String, Boolean> strict = new HashMap<>();
    for (String code : st.sa) {
      Option c = options.get(code);
      if (c == null) continue;
      for (ClassOf k : c.classes) {
        if (t != null && !t.group.isEmpty() && !k.group.equals(t.group)) continue;
        List<String> l = byClass.computeIfAbsent(k.name, x -> new ArrayList<>());
        if (!l.contains(code)) l.add(code);
        strict.merge(k.name, k.strict, (a, b) -> a && b);
      }
    }
    for (Map.Entry<String, List<String>> e : byClass.entrySet()) {
      List<String> l = e.getValue(), names = new ArrayList<>();
      if (l.size() < 2) continue;
      Level level = strict.get(e.getKey()) ? Level.BAD : Level.WARN;
      for (String x : l) names.add(x + (options.get(x).title.isEmpty() ? "" : " (" + options.get(x).title + ")"));
      r.add(level, "Conflict: only one " + e.getKey() + " option at a time, but the FA has " + String.join(" and ", names) + ".");
      for (String x : l) {
        List<String> others = new ArrayList<>(l);
        others.remove(x);
        r.mark(x, level, "conflicts with " + String.join(", ", others));
      }
    }
  }
}
