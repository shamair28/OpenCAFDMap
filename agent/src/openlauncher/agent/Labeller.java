package openlauncher.agent;

import com.bmw.esys.domain.jaxb.caf1.Caf1;
import com.bmw.esys.domain.jaxb.caf1.TDatagroup;
import com.bmw.esys.domain.jaxb.caf1.TFunction;
import com.bmw.esys.domain.jaxb.caf1.TInterpretations;
import com.bmw.esys.domain.jaxb.caf1.TSWEHeader;
import com.bmw.esys.domain.jaxb.caf1.TSWEIdent;
import com.bmw.esys.domain.jaxb.caf1.TStorageInfo;
import com.bmw.esys.domain.jaxb.caf1.TValue;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Puts names on the CAFD E-Sys has in memory: groups, functions and values go from "." to BMW / community names and derived value labels, taken from
 * the definition first and then, for whatever is still a placeholder, from the untrimmed packs. It never changes coding data.
 */
final class Labeller {
  private Labeller() { }

  static final class Id {
    final String cafd, version;

    Id(String cafd, String version) { this.cafd = cafd; this.version = version; }

    static Id of(Caf1 caf) {
      TSWEHeader h = caf.getSweHeader();
      TSWEIdent i = h == null ? null : h.getCafIdent();
      if (i == null) return new Id("00000000", "000_000_000");
      return new Id(Text.pad(i.getId(), 8), Text.pad(i.getMainVersion(), 3) + "_" + Text.pad(i.getSubVersion(), 3) + "_" + Text.pad(i.getPatchVersion(), 3));
    }

    String tag() { return "CAFD_" + cafd + "_" + version; }

    @Override public String toString() { return tag(); }
  }

  static final class Stats {
    int groups, functions, values, read, untrimmed, byField, transferred;

    @Override public String toString() {
      return " (groups=" + groups + ", fns=" + functions + ", values=" + values + ", read=" + read + ", untrimmed=" + untrimmed
          + (byField > 0 ? " incl. " + byField + " by field position" : "") + (transferred > 0 ? " incl. " + transferred + " transferred (unverified)" : "") + ")";
    }
  }

  /** The names a CAFD had when E-Sys loaded it. Every labelling starts from them, so names and notes of an earlier pass never pile up. */
  static final class Original {
    private final List<String> names = new ArrayList<>();
    private final String ecu;

    Original(Caf1 caf) {
      ecu = caf.getSweHeader() == null ? null : caf.getSweHeader().getEcuName();
      walk(caf, false);
    }

    void restore(Caf1 caf) {
      if (caf.getSweHeader() != null) caf.getSweHeader().setEcuName(ecu);
      walk(caf, true);
    }

    private int at;

    private void walk(Caf1 caf, boolean put) {
      at = 0;
      if (caf.getData() == null || caf.getData().getDatagroup() == null) return;
      for (TDatagroup g : caf.getData().getDatagroup()) {
        if (put) g.setName(next()); else names.add(g.getName());
        if (g.getFunction() == null) continue;
        for (TFunction f : g.getFunction()) {
          if (put) { f.setName(next()); f.setComment(next()); } else { names.add(f.getName()); names.add(f.getComment()); }
          if (f.getCondParam() == null) continue;
          for (TFunction.CondParam p : f.getCondParam()) if (put) p.setParamName(next()); else names.add(p.getParamName());
        }
      }
    }

    private String next() { return names.get(at++); }

    /** Does it still fit (E-Sys hasn't changed the CAFD's structure since)? */
    boolean fits(Caf1 caf) { return names.size() == new Original(caf).names.size(); }
  }

  static String hex(TValue v) {
    if (v == null) return "";
    List<TValue.UnitVal> u = v.getUnitVal();
    if (u == null || u.isEmpty()) return "";
    if (u.size() == 1) return u.get(0) == null ? "" : Text.hex(u.get(0).getValue());
    StringBuilder sb = new StringBuilder();
    for (TValue.UnitVal x : u) if (x != null) sb.append(Text.hex(x.getValue()));
    return sb.toString();
  }

  static int start(TFunction f) {
    TStorageInfo s = f.getStorageInfo();
    return s == null || s.getStart() == null ? 0 : s.getStart().intValue();
  }

  static int end(TFunction f) {
    TStorageInfo s = f.getStorageInfo();
    return s == null || s.getEnd() == null ? start(f) : s.getEnd().intValue();
  }

  static String mask(TFunction f) {
    TStorageInfo s = f.getStorageInfo();
    return s == null || s.getMask() == null || Text.blank(s.getMask().getValue()) ? "11111111b" : Text.normMask(s.getMask().getValue());
  }

  /** Same as untrimmed.rs layout_hash: md5 of "start:end:mask;..." over the group's functions, 16 hex characters. */
  static String layoutHash(List<? extends TFunction> fns) {
    StringBuilder sb = new StringBuilder(fns.size() * 18);
    for (TFunction f : fns) {
      if (sb.length() > 0) sb.append(';');
      sb.append(start(f)).append(':').append(end(f)).append(':').append(mask(f));
    }
    try {
      return Text.hex(MessageDigest.getInstance("MD5").digest(sb.toString().getBytes(StandardCharsets.US_ASCII))).substring(0, 16).toLowerCase(Locale.ROOT);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** PSdZ treats these names as structural metadata, not display labels: such groups keep all their own names. */
  private static boolean reserved(String n) {
    return "TL_ID".equalsIgnoreCase(n) || "CAF_ID".equalsIgnoreCase(n) || "SIGNATURE".equalsIgnoreCase(n);
  }

  static Stats label(Caf1 caf, Id id, Def def, Pack pack) {
    Stats st = new Stats();
    if (caf.getSweHeader() != null) caf.getSweHeader().setEcuName(def != null ? def.ecu : "CAFD_" + id.cafd);
    if (caf.getData() == null || caf.getData().getDatagroup() == null) return st;
    for (TDatagroup g : caf.getData().getDatagroup()) {
      String addr = g.getAddress() == null ? "" : g.getAddress().toUpperCase(Locale.ROOT);
      Def.Group gd = def == null ? null : def.groups.get(addr);
      if ("SYSTEM".equalsIgnoreCase(g.getDatagroupClass()) || reserved(g.getName()) || (gd != null && reserved(gd.name))) continue;
      new GroupPass(st, id, def, pack, g, addr, gd).run();
    }
    return st;
  }

  /** one datagroup */
  private static final class GroupPass {
    final Stats st;
    final Id id;
    final Def def;
    final Pack pack;
    final TDatagroup g;
    final String addr;
    final Def.Group gd;
    final List<TDatagroup.Function> fns;
    /** names packed for exactly this layout: BMW's own, and transferred ones (realign decided about this layout) */
    Pack.Layout own, transferred;

    GroupPass(Stats st, Id id, Def def, Pack pack, TDatagroup g, String addr, Def.Group gd) {
      this.st = st; this.id = id; this.def = def; this.pack = pack; this.g = g; this.addr = addr; this.gd = gd;
      fns = g.getFunction();
    }

    void run() {
      if (gd != null && !Text.blank(gd.name)) { g.setName(gd.name); st.groups++; }
      else if (Text.blank(g.getName()) || g.getName().equals(".")) { g.setName("Group_" + addr); st.groups++; }
      if (pack != null) {
        if (fns != null && !fns.isEmpty()) {
          String key = addr + "|" + layoutHash(fns);
          own = pack.bmw.get(key);
          transferred = pack.transferred.get(key);
        }
        if (Text.isPlaceholder(g.getName())) {
          String n = own != null && !Text.blank(own.name) ? own.name : transferred != null && !Text.blank(transferred.name) ? transferred.name
              : pack.groupNames.get(addr);
          if (!Text.blank(n) && !reserved(n)) { g.setName(n); st.untrimmed++; }      // reserved: a SYSTEM name from another version
        }
      }
      if (fns != null) for (TFunction f : fns) function(f);
    }

    private void function(TFunction f) {
      int start = start(f), end = end(f);
      String mask = mask(f);
      // several functions share a byte with different masks: identity is (start, end, mask)
      Def.Function fd = Def.match(def, gd, start, end, mask, fns.size());
      if (fd != null && !fd.name.isEmpty()) {
        f.setName(fd.name);
        if (!fd.comment.isEmpty()) f.setComment(fd.comment);
        st.functions++;
      } else if (Text.blank(f.getName()) || f.getName().equals(".")) {
        f.setName(g.getName() + "_Byte_" + start + (end > start ? "_" + end : ""));
        st.functions++;
      }

      List<TFunction.CondParam> cps = f.getCondParam();
      int n = cps == null ? 0 : cps.size();
      String[] hex = new String[n];
      for (int k = 0; k < n; k++) hex[k] = hex(cps.get(k).getValues());

      Pack.Field values = null;                          // the packed field whose value names this function uses
      Map<String, String> matched = null;                // or value names found by field position
      if (pack != null) {
        String field = start + "|" + end + "|" + mask, at = addr + "|" + field;
        Pack.Field o = own == null ? null : own.fields.get(field), t = transferred == null ? null : transferred.fields.get(field);
        boolean ownNamed = o != null && o.named();
        values = o;
        Set<String> codes = new HashSet<>(n * 2);
        for (String h : hex) if (!h.isEmpty()) codes.add(h);
        if (ownNamed && Text.isPlaceholder(f.getName())) {
          Pack.Pick p = Pack.pick(o.choices, o.name, id.version);
          boolean ok = o.namesAll(codes, false);
          f.setName(ok && p.proven ? p.name : p.name + Pack.MARK);
          if (!ok) note(f, Pack.VALUES_NOTE);
          if (!p.proven) note(f, Pack.versionsNote(p.near));
          String e = pack.esysPlusName(at, p.name);
          if (e != null) note(f, Pack.esysPlusNote(e));
          st.untrimmed++;
        } else if (t != null && t.named() && !ownNamed && Text.isPlaceholder(f.getName())
            && (t.namesAll(codes, true) || (fns.size() == 1 && end > start))) {
          // a layout realign decided: its name for this field. A one-function group of more than one byte needs no value names (realign checked its
          // values or its shape)
          f.setName(t.name + Pack.MARK);
          note(f, Pack.TRANSFER_NOTE);
          values = t;
          st.untrimmed++;
          st.transferred++;
        } else {
          // E-Sys Plus names by field only for layouts realign didn't decide; where it decided and left this field out, BMW's own name by field may
          // still apply, as in the definition build (apply_untrimmed_fields)
          Pack.Match m = transferred == null && !ownNamed && Text.isPlaceholder(f.getName()) ? pack.transferMatch(at, codes) : null;
          if (m != null) {
            f.setName(m.name + Pack.MARK);
            note(f, Pack.TRANSFER_NOTE);
            values = null;
            matched = m.values;
            st.untrimmed++;
            st.transferred++;
          } else if (!ownNamed && (m = pack.fieldMatch(at, codes)) != null) {
            if (Text.isPlaceholder(f.getName())) {
              f.setName(m.name + Pack.MARK);
              note(f, Pack.POS_NOTE);
              String e = pack.esysPlusName(at, m.name);
              if (e != null) note(f, Pack.esysPlusNote(e));
              matched = m.values;
              st.untrimmed++;
              st.byField++;
            } else if (f.getName().equalsIgnoreCase(m.name) || f.getName().equalsIgnoreCase(m.name + Pack.MARK)) {
              matched = m.values;                        // named otherwise (definition, cheat sheet): its values stay as they are
            }
          }
        }
      }

      TInterpretations read = f.getInterpretation();
      String readHex = read == null ? "" : hex(read.getValues()), readLabel = null;
      for (int k = 0; k < n; k++) {
        String h = hex[k], number = "wert_" + (k < 9 ? "0" : "") + (k + 1), label = null;
        // the label for this exact position first (the same code can appear in several values), if its code still agrees; then by code
        if (fd != null) {
          Def.Value v = k < fd.byIdx.length ? fd.byIdx[k] : null;
          if (v != null && (v.code.isEmpty() || h.isEmpty() || v.code.equals(h))) label = v.label;
          if (label == null && !h.isEmpty()) label = fd.values.get(h);
        }
        if (label == null) label = number;
        if (!h.isEmpty() && (values != null || matched != null) && Text.isPlaceholder(label)) {
          String v = values == null ? null : values.value(h);
          if (values != null && values.valueChoices != null && values.valueChoices.get(h) != null) v = Pack.pick(values.valueChoices.get(h), v, id.version).name;
          if (Text.blank(v) && matched != null) v = matched.get(h);
          if (!Text.blank(v)) {
            int hint = label.indexOf('[');
            label = number + " " + v + (hint >= 0 ? " " + label.substring(hint) : "");
            st.untrimmed++;
          }
        }
        cps.get(k).setParamName(label);
        st.values++;
        if (readLabel == null && !h.isEmpty() && h.equals(readHex)) readLabel = label;
      }

      if (read == null) return;
      if (readLabel != null) { read.setParamName(readLabel); st.read++; }
      else if (Text.blank(read.getParamName()) || read.getParamName().equals(".")) { read.setParamName("custom_wert"); st.read++; }
    }
  }

  private static void note(TFunction f, String note) {
    String c = f.getComment();
    f.setComment(Text.blank(c) ? note : c + " | " + note);
  }
}
