package openlauncher.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * Untrimmed names of one CAFD id, packed by datagroup layout (ocm-core untrimmed.rs writes the packs and holds the same rules). They name whatever is
 * still a placeholder, so CAFD versions that have no definition yet get names too:
 * <pre>
 *   definitions/untrimmed/bmw/&lt;id&gt;.tsv.gz                    BMW's own names
 *   definitions/untrimmed/transferred/&lt;id&gt;.tsv.gz            names from E-Sys Plus's reference CAFDs, put back on the layouts they were made for;
 *                                                            always marked unverified
 *   definitions/untrimmed/transferred/rejected/&lt;id&gt;.tsv.gz   E-Sys Plus names BMW's own names contradict: only mentioned in comments
 * </pre>
 */
final class Pack {
  /** every name not proven for this CAFD version ends in it (= untrimmed.rs UNVERIFIED) */
  static final String MARK = " (?)";
  static final String POS_NOTE = "BMW untrimmed name from another version of this CAFD, matched by field position only "
      + "(this group's layout isn't packaged): unverified";
  static final String TRANSFER_NOTE = "Name from E-Sys Plus's reference CAFD, matched to this version by field, value codes and coding "
      + "rules; not BMW's own name for this version: unverified, check before coding";
  static final String VALUES_NOTE = "BMW name from a version with the same layout, but this function has value codes that version "
      + "doesn't name (the field may have been reused): unverified";
  /** = untrimmed.rs DIFFERS: how a rejected row says that BMW's own name differs */
  private static final String REJECTED_DIFFERS = "BMW's own name for this field in this layout is ";

  static String esysPlusNote(String name) {
    return "E-Sys Plus's reference names this field " + name;
  }

  static String versionsNote(String near) {
    return "BMW names this field differently in other versions with the same layout; this name is from "
        + (near != null ? near + ", the nearest packaged version" : "another version") + ": unverified";
  }

  static final class Field {
    /** null: only value rows */
    String name;
    final Map<String, String> values = new HashMap<>();
    /** name -> the CAFD versions that use it, where BMW names the field differently between versions */
    Map<String, String[]> choices;
    /** the same for value names: hex -> name -> versions */
    Map<String, Map<String, String[]>> valueChoices;

    boolean named() { return name != null && !name.isEmpty(); }

    String value(String hex) {
      String v = values.get(hex);
      return v == null || v.isEmpty() ? null : v;
    }

    /** Does it name a value for every code? {@code strict}: a transferred name needs them all; BMW's own layout only when it names values at all. */
    boolean namesAll(Iterable<String> hexes, boolean strict) {
      if (!strict && values.isEmpty()) return true;
      for (String h : hexes) if (value(h) == null) return false;
      return true;
    }
  }

  static final class Layout {
    String name;
    final Map<String, Field> fields = new LinkedHashMap<>();
  }

  /** a name for a field in some layout, with its value names (upper-case hex) */
  static final class Match {
    final String name;
    final Map<String, String> values;

    Match(String name, Map<String, String> values) { this.name = name; this.values = values; }
  }

  /** "address|layout hash" -> names for exactly that layout */
  final Map<String, Layout> bmw = new LinkedHashMap<>(), transferred = new LinkedHashMap<>();
  /** address -> group name, whatever the layout */
  final Map<String, String> groupNames = new HashMap<>();
  private final Map<String, Map<String, String>> rejected = new HashMap<>();
  private final Map<String, List<Match>> bmwByField, transferredByField;

  /** The packs of a CAFD id in {@code definitions/untrimmed}, or null when it has none. */
  static Pack load(File untrimmed, String cafId) throws IOException {
    if (untrimmed == null) return null;
    String name = cafId + ".tsv.gz";
    File t = new File(untrimmed, "transferred"), own = new File(new File(untrimmed, "bmw"), name), tf = new File(t, name);
    if (!own.exists() && !tf.exists()) return null;
    return new Pack(own, tf, new File(new File(t, "rejected"), name));
  }

  private Pack(File own, File tf, File rejectedFile) throws IOException {
    if (own.exists()) read(own, bmw);
    if (tf.exists()) read(tf, transferred);                       // BMW's own group names come first
    if (rejectedFile.exists()) readRejected(rejectedFile);
    bmwByField = byField(bmw);
    transferredByField = byField(transferred);
  }

  private static BufferedReader open(File f) throws IOException {
    return new BufferedReader(new InputStreamReader(new GZIPInputStream(new FileInputStream(f), 32768), StandardCharsets.UTF_8), 32768);
  }

  private void read(File f, Map<String, Layout> into) throws IOException {
    try (BufferedReader r = open(f)) {
      String line;
      while ((line = r.readLine()) != null) {
        if (line.isEmpty() || line.charAt(0) == '#') continue;
        String[] p = line.split("\t", -1);
        if (p.length < 8) continue;
        char kind = p[0].length() == 1 ? p[0].charAt(0) : 0;
        if (kind == 'G' && p[2].equals("*")) { groupNames.putIfAbsent(p[1], p[7]); continue; }
        Layout g = into.computeIfAbsent(p[1] + "|" + p[2], k -> new Layout());
        if (kind == 'G') { g.name = p[7]; continue; }
        if (kind != 'F' && kind != 'V' && kind != 'W' && kind != 'X') continue;
        Field d = g.fields.computeIfAbsent(p[3] + "|" + p[4] + "|" + p[5], k -> new Field());
        if (kind == 'F') d.name = p[7];
        else if (kind == 'V') d.values.put(p[6], p[7]);
        else {
          String[] versions = p.length > 8 && !p[8].isEmpty() ? p[8].split(",", -1) : new String[0];
          if (kind == 'W') { if (d.choices == null) d.choices = new TreeMap<>(); d.choices.put(p[7], versions); }
          else { if (d.valueChoices == null) d.valueChoices = new HashMap<>(); d.valueChoices.computeIfAbsent(p[6], k -> new TreeMap<>()).put(p[7], versions); }
        }
      }
    }
  }

  private void readRejected(File f) throws IOException {
    try (BufferedReader r = open(f)) {
      String line;
      while ((line = r.readLine()) != null) {
        String[] p = line.split("\t", -1);
        if (!p[0].equals("F") || p.length < 9 || !p[8].startsWith(REJECTED_DIFFERS)) continue;
        Map<String, String> m = rejected.computeIfAbsent(p[1] + "|" + p[3] + "|" + p[4] + "|" + Text.normMask(p[5]), k -> new HashMap<>());
        for (String own : p[8].substring(REJECTED_DIFFERS.length()).split(" / ")) m.putIfAbsent(own.trim().toUpperCase(Locale.ROOT), p[7]);
      }
    }
  }

  /** "address|start|end|mask" -> the names every layout gives that field */
  private static Map<String, List<Match>> byField(Map<String, Layout> layouts) {
    Map<String, List<Match>> out = new HashMap<>();
    for (Map.Entry<String, Layout> g : layouts.entrySet()) {
      String addr = g.getKey().substring(0, g.getKey().indexOf('|') + 1);
      for (Map.Entry<String, Field> e : g.getValue().fields.entrySet()) {
        Field d = e.getValue();
        if (d.name == null) continue;
        Map<String, String> v = d.values;
        for (String h : d.values.keySet()) {
          if (h.equals(h.toUpperCase(Locale.ROOT))) continue;
          v = new HashMap<>();
          for (Map.Entry<String, String> x : d.values.entrySet()) v.put(x.getKey().toUpperCase(Locale.ROOT), x.getValue());
          break;
        }
        List<Match> l = out.computeIfAbsent(addr + e.getKey(), k -> new ArrayList<>(2));
        l.add(new Match(d.name, v));
        // named differently by version: every name goes in, so the field never agrees
        if (d.choices != null) for (String n : d.choices.keySet()) if (!n.equals(d.name)) l.add(new Match(n, v));
      }
    }
    return out;
  }

  private static final int FLAG_CODES = 2;

  /**
   * Realigned transferred name for a field (untrimmed.rs transfer_match), or null. Every reference layout naming exactly this field that names all its
   * value codes must agree. On/off flags and reserved bits (no more than FLAG_CODES value codes) also need the same coding-rule print, which only the
   * definition build can compute: here they stay placeholders until the on-demand definition arrives.
   */
  Match transferMatch(String addrField, java.util.Set<String> hexes) {
    List<Match> cand = transferredByField.get(addrField);
    if (cand == null || hexes.size() <= FLAG_CODES) return null;
    Match found = null;
    next:
    for (Match m : cand) {
      for (String h : hexes) if (Text.blank(m.values.get(h))) continue next;
      if (found == null) found = m;
      else if (!found.name.toUpperCase(Locale.ROOT).equals(m.name.toUpperCase(Locale.ROOT))) return null;
    }
    return found;
  }

  /**
   * Field fallback (untrimmed.rs field_match, issue #8) for groups whose layout isn't packaged: the layouts with exactly this field that name no value
   * code the function lacks must all agree. A guess, since BMW reassigns bits between versions, so the name gets MARK.
   */
  Match fieldMatch(String addrField, java.util.Set<String> hexes) {
    List<Match> cand = bmwByField.get(addrField);
    if (cand == null) return null;
    Match first = null;
    Map<String, String> vals = null;
    List<String> clash = null;
    next:
    for (Match m : cand) {
      for (String h : m.values.keySet()) if (!hexes.contains(h)) continue next;
      if (first == null) { first = m; continue; }
      if (!first.name.equals(m.name)) return null;
      if (vals == null) vals = new HashMap<>(first.values);
      for (Map.Entry<String, String> v : m.values.entrySet()) {
        String have = vals.get(v.getKey());
        if (have != null && !have.equals(v.getValue())) { if (clash == null) clash = new ArrayList<>(); clash.add(v.getKey()); }
        else vals.put(v.getKey(), v.getValue());
      }
    }
    if (first == null || vals == null) return first;
    if (clash != null) vals.keySet().removeAll(clash);
    return new Match(first.name, vals);
  }

  /** E-Sys Plus's rejected name for this field where it carries this BMW name (untrimmed.rs esysplus_name), or null */
  String esysPlusName(String addrField, String name) {
    Map<String, String> m = rejected.get(addrField);
    if (m == null) return null;
    String n = name == null ? "" : name;
    if (n.endsWith(MARK)) n = n.substring(0, n.length() - MARK.length());
    return m.get(n.trim().toUpperCase(Locale.ROOT));
  }

  static final class Pick {
    final String name, near;
    final boolean proven;

    Pick(String name, boolean proven, String near) { this.name = name; this.proven = proven; this.near = near; }
  }

  /**
   * BMW's own name for CAFD version {@code ver} of a field that versions with the same layout name differently (W / X rows; untrimmed.rs pick): a
   * packaged version gets its own name, any other the nearest packaged version's (the older one on a tie), unproven.
   */
  static Pick pick(Map<String, String[]> choices, String def, String ver) {
    if (choices == null) return new Pick(def, true, null);
    boolean any = false;
    for (Map.Entry<String, String[]> c : choices.entrySet()) {     // in name order
      if (c.getValue().length > 0 && !c.getValue()[0].isEmpty()) any = true;
      if (Arrays.asList(c.getValue()).contains(ver)) return new Pick(c.getKey(), true, null);
    }
    if ((!Text.blank(def) && !choices.containsKey(def)) || !any) return new Pick(def, false, null);
    long k = versionNumber(ver), bestGap = 0;
    String bestVer = null, bestName = null;
    boolean bestLater = false;
    for (Map.Entry<String, String[]> c : choices.entrySet()) {
      for (String v : c.getValue()) {
        if (v.isEmpty()) continue;
        long n = versionNumber(v), gap = Math.abs(n - k);
        boolean later = n > k;
        int cmp = bestVer == null ? -1 : Long.compare(gap, bestGap);
        if (cmp == 0) cmp = Boolean.compare(later, bestLater);
        if (cmp == 0) cmp = v.compareTo(bestVer);
        if (cmp == 0) cmp = c.getKey().compareTo(bestName);
        if (cmp < 0) { bestGap = gap; bestLater = later; bestVer = v; bestName = c.getKey(); }
      }
    }
    return new Pick(bestName, false, bestVer);
  }

  private static long versionNumber(String v) {
    long n = 0;
    String[] p = v.split("_");
    for (int i = 0; i < 3; i++) n = n * 1000 + (i < p.length ? Math.max(0, Text.number(p[i])) : 0);
    return n;
  }
}
