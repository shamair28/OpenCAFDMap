package openlauncher.agent;

import com.bmw.esys.domain.base.caf.TCAF;
import com.bmw.esys.domain.base.caf.TData;
import com.bmw.esys.domain.base.caf.TDatagroup;
import com.bmw.esys.domain.base.caf.TFunction;
import com.bmw.esys.domain.base.caf.TInterpretations;
import com.bmw.esys.domain.base.caf.TParamCluster;
import com.bmw.esys.domain.base.caf.TSWEHeader;
import com.bmw.esys.domain.base.caf.TSWEIdent;
import com.bmw.esys.domain.base.caf.TStorageInfo;
import com.bmw.esys.domain.base.caf.TValue;
import com.bmw.esys.domain.base.fal.TFaList;
import com.bmw.esys.domain.base.fal.TFzgAuftrag;
import com.bmw.esys.domain.base.fal.THeader;
import com.bmw.esys.domain.base.fal.TStandardFA;
import com.bmw.esys.domain.base.fp.TCategory;
import com.bmw.esys.domain.base.fp.TFzgProfil;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

/** The agent's tests that need no E-Sys: {@code agent\build.ps1} and GitHub run them. Every {@code test...} method is one test. */
public final class Tests {
  static File tmp;

  public static void main(String[] args) throws Exception {
    tmp = Files.createTempDirectory("agent-tests").toFile();
    int failed = 0, n = 0;
    for (Method m : Tests.class.getDeclaredMethods()) {
      if (!m.getName().startsWith("test")) continue;
      n++;
      try {
        m.invoke(null);
      } catch (java.lang.reflect.InvocationTargetException e) {
        failed++;
        System.err.println("FAILED " + m.getName() + ": " + e.getCause());
        e.getCause().printStackTrace();
      }
    }
    try (java.util.stream.Stream<java.nio.file.Path> s = Files.walk(tmp.toPath())) { s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
    System.out.println("agent tests: " + (n - failed) + " of " + n + " passed");
    System.exit(failed == 0 ? 0 : 1);
  }

  static void eq(Object want, Object got) {
    if (!Objects.equals(want, got)) throw new AssertionError("expected <" + want + "> but got <" + got + ">");
  }

  static void yes(boolean b, String what) { if (!b) throw new AssertionError(what); }

  static File file(String name, String text) throws IOException {
    File f = new File(tmp, name);
    f.getParentFile().mkdirs();
    byte[] b = text.getBytes(StandardCharsets.UTF_8);
    if (name.endsWith(".gz")) {
      ByteArrayOutputStream o = new ByteArrayOutputStream();
      try (GZIPOutputStream z = new GZIPOutputStream(o)) { z.write(b); }
      b = o.toByteArray();
    }
    Files.write(f.toPath(), b);
    return f;
  }

  // ---------------------------------------------------------------- text rules

  /** The hand-written placeholder check must be the regular expressions it replaces (they're also in ocm-core). */
  static void testPlaceholdersAreTheSameAsTheRegularExpressions() {
    String[] parts = { "Group_", "wert_", "01", "1", "_", "*", " ", "[SA5AC]", "[", "]", "_Byte_", "3000", "ABCD", "abcg", ".", "name", "0_0_255", "\n", "ü", "\u00a0", "" };
    Random r = new Random(7);
    for (int i = 0; i < 300_000; i++) {
      StringBuilder sb = new StringBuilder();
      for (int k = r.nextInt(6); k >= 0; k--) sb.append(parts[r.nextInt(parts.length)]);
      String s = sb.toString();
      boolean want = s.isEmpty() || s.equals(".") || s.equals("custom_wert") || s.matches("Group_[0-9A-Fa-f]{4}") || s.contains("_Byte_") || s.matches(".+_[0-9]+_[0-9]+_[0-9]+")
          || s.matches("\\*?[\\s\\u00a0]*wert_[0-9]+([\\s\\u00a0]*\\[[^\\]]*\\])?");
      if (want != Text.isPlaceholder(s)) throw new AssertionError("<" + s + "> should be " + want);
    }
  }

  static void testMasks() {
    eq("11111111b", Text.normMask("FF"));
    eq("01100000b", Text.normMask(" 60 "));
    eq("00000001b", Text.normMask("1"));
    eq("01100000b", Text.normMask("01100000B"));
    eq("00000111b", Text.normMask("00000111b"));
    eq("", Text.normMask(null));
  }

  static void testNumbers() {
    eq(12, Text.number("12"));
    eq(7, Text.number(" 007x"));
    eq(-1, Text.number("x7"));
    eq(-1, Text.number(""));
    eq("007", Text.pad3(7));
    eq("0AFF", Text.hex4(0xAFF));
    eq("0000ABCD", Text.pad("abcd", 8));
  }

  // ---------------------------------------------------------------- a small CAFD, made of the classes of each E-Sys generation

  /** The tests about names run once with E-Sys 25.x's CAFD classes and once with E-Sys 3.x's: the results must be the same. */
  abstract static class Make {
    /** our view of an object -> E-Sys's object */
    final Map<Object, Object> raw = new IdentityHashMap<>();

    <T> T know(T view, Object model) { raw.put(view, model); return view; }

    abstract Caf caf(String id, String main, String sub, String patch);

    abstract Caf.Group group(Caf c, String address, String kind);

    Caf.Group group(Caf c, String address) { return group(c, address, null); }

    abstract Caf.Function fn(Caf.Group g, int start, int end, String mask, String read, String... values);
  }

  static byte[] bytes(String hex) {
    byte[] b = new byte[hex.length() / 2];
    for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
    return b;
  }

  static final class Make25 extends Make {
    static com.bmw.esys.domain.jaxb.caf1.TValue value(String hex) {
      com.bmw.esys.domain.jaxb.caf1.TValue v = new com.bmw.esys.domain.jaxb.caf1.TValue();
      com.bmw.esys.domain.jaxb.caf1.TValue.UnitVal u = new com.bmw.esys.domain.jaxb.caf1.TValue.UnitVal();
      u.setValue(bytes(hex));
      v.getUnitVal().add(u);
      return v;
    }

    @Override Caf caf(String id, String main, String sub, String patch) {
      com.bmw.esys.domain.jaxb.caf1.Caf1 c = new com.bmw.esys.domain.jaxb.caf1.Caf1();
      c.getSweHeader().getCafIdent().setId(id);
      c.getSweHeader().getCafIdent().setMainVersion(main);
      c.getSweHeader().getCafIdent().setSubVersion(sub);
      c.getSweHeader().getCafIdent().setPatchVersion(patch);
      return new Caf25(c);
    }

    @Override Caf.Group group(Caf c, String address, String kind) {
      com.bmw.esys.domain.jaxb.caf1.TData.Datagroup g = new com.bmw.esys.domain.jaxb.caf1.TData.Datagroup();
      g.setAddress(address);
      if (kind != null) g.setDatagroupClass(kind);
      ((com.bmw.esys.domain.jaxb.caf1.Caf1) c.model()).getData().getDatagroup().add(g);
      return know(new Caf25.GroupOf(g), g);
    }

    @Override Caf.Function fn(Caf.Group g, int start, int end, String mask, String read, String... values) {
      com.bmw.esys.domain.jaxb.caf1.TDatagroup.Function f = new com.bmw.esys.domain.jaxb.caf1.TDatagroup.Function();
      com.bmw.esys.domain.jaxb.caf1.TStorageInfo s = new com.bmw.esys.domain.jaxb.caf1.TStorageInfo();
      s.setStart(BigInteger.valueOf(start));
      s.setEnd(BigInteger.valueOf(end));
      s.setMask(new com.bmw.esys.domain.jaxb.caf1.TStorageInfo.Mask());
      s.getMask().setValue(mask);
      f.setStorageInfo(s);
      for (String v : values) {
        com.bmw.esys.domain.jaxb.caf1.TFunction.CondParam p = new com.bmw.esys.domain.jaxb.caf1.TFunction.CondParam();
        p.setValues(value(v));
        f.getCondParam().add(p);
      }
      com.bmw.esys.domain.jaxb.caf1.TInterpretations i = new com.bmw.esys.domain.jaxb.caf1.TInterpretations();
      i.setValues(value(read));
      f.setInterpretation(i);
      ((com.bmw.esys.domain.jaxb.caf1.TDatagroup) raw.get(g)).getFunction().add(f);
      return new Caf25.FunctionOf(f);
    }
  }

  /**
   * An object for one of E-Sys 3.x's JAXB 1 interfaces: keeps what's set, makes its lists by itself, and is equal only to itself, like theirs.
   *
   * @param with name, value, name, value: what the interface only lets us read
   */
  @SuppressWarnings("unchecked")
  static <T> T bean(Class<T> type, Object... with) {
    Map<String, Object> has = new java.util.HashMap<>();
    for (int i = 0; i < with.length; i += 2) has.put((String) with[i], with[i + 1]);
    return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (self, m, a) -> {
      String n = m.getName();
      if (n.equals("equals")) return self == a[0];
      if (n.equals("hashCode")) return System.identityHashCode(self);
      if (n.equals("toString")) return type.getSimpleName() + has;
      if (n.startsWith("set")) { has.put(n.substring(3), a[0]); return null; }
      if (m.getReturnType() == List.class) return has.computeIfAbsent(n.substring(3), k -> new ArrayList<>());
      Object v = has.get(n.substring(3));
      return v != null || !m.getReturnType().isPrimitive() ? v : m.getReturnType() == short.class ? (Object) (short) 0 : (Object) 0;
    });
  }

  @SuppressWarnings("unchecked")
  static final class Make3 extends Make {
    static TValue value(String hex) {
      TValue v = bean(TValue.class);
      TValue.UnitValType u = bean(TValue.UnitValType.class);
      u.setValue(bytes(hex));
      v.getUnitVal().add(u);
      return v;
    }

    @Override Caf caf(String id, String main, String sub, String patch) {
      TSWEIdent i = bean(TSWEIdent.class);
      i.setId(id);
      i.setMainVersion(main);
      i.setSubVersion(sub);
      i.setPatchVersion(patch);
      return new Caf3(bean(TCAF.class, "SweHeader", bean(TSWEHeader.class, "CafIdent", i), "Data", bean(TData.class)));
    }

    @Override Caf.Group group(Caf c, String address, String kind) {
      TDatagroup g = bean(TDatagroup.class);
      g.setAddress(address);
      g.setName(".");
      if (kind != null) g.setDatagroupClass(kind);
      ((TCAF) c.model()).getData().getDatagroup().add(g);
      return know(new Caf3.GroupOf(g), g);
    }

    @Override Caf.Function fn(Caf.Group g, int start, int end, String mask, String read, String... values) {
      TFunction f = bean(TFunction.class);
      f.setName(".");
      TStorageInfo s = bean(TStorageInfo.class);
      s.setStart(BigInteger.valueOf(start));
      s.setEnd(BigInteger.valueOf(end));
      TStorageInfo.MaskType m = bean(TStorageInfo.MaskType.class);
      m.setValue(mask);
      s.setMask(m);
      f.setStorageInfo(s);
      for (String v : values) {
        TParamCluster p = bean(TParamCluster.class);
        p.setValues(value(v));
        f.getCondParam().add(p);
      }
      TInterpretations i = bean(TInterpretations.class);
      i.setValues(value(read));
      f.setInterpretation(i);
      ((TDatagroup) raw.get(g)).getFunction().add(f);
      return new Caf3.FunctionOf(f);
    }
  }

  static Make[] both() { return new Make[] { new Make25(), new Make3() }; }

  static final String DEF = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<CafdDefinition schemaVersion=\"2\" ecu=\"TEST_ECU\">\n<Group id=\"3000\" name=\"A &amp; B\">\n"
      + "<Function name=\"LIGHT\" start=\"0\" end=\"0\" mask=\"00000001b\" comment=\"what it does\"><Value code=\"00\" label=\"wert_01 aus\" idx=\"0\"/>"
      + "<Value code=\"01\" label=\"wert_02 an\" idx=\"1\"/><Value code=\"01\" label=\"wert_03 an [default]\" idx=\"2\"/></Function>\n"
      + "<Function name=\"3000_0_0_254\" start=\"0\" end=\"0\" mask=\"11111110b\"><Value code=\"02\" label=\"wert_01 [SA5AC]\" idx=\"0\"/></Function>\n</Group></CafdDefinition>\n";

  static void testLabelsFromADefinition() throws Exception {
    Def d = Def.load(file("def.xml", DEF));
    for (Make m : both()) {
      Caf c = m.caf("7083", "1", "2", "3");
      Caf.Group g = m.group(c, "3000"), sys = m.group(c, "3001", "SYSTEM");
      Caf.Function f = m.fn(g, 0, 0, "00000001b", "01", "00", "01", "01"), h = m.fn(g, 0, 0, "11111110b", "09", "02"), other = m.fn(g, 1, 2, "11111111b", "0102"),
          s = m.fn(sys, 0, 0, "11111111b", "00", "00");
      eq("CAFD_00007083_001_002_003", c.id().tag());
      Labeller.label(c, c.id(), d, null);
      eq("TEST_ECU", c.ecu());
      eq("A & B", g.name());
      eq("LIGHT", f.name());
      eq("what it does", f.comment());
      eq("wert_01 aus", f.values().get(0).name());
      eq("wert_02 an", f.values().get(1).name());
      eq("wert_03 an [default]", f.values().get(2).name());                                 // the same code twice: by position
      eq("wert_02 an", f.read().name());
      eq("wert_01 [SA5AC]", h.values().get(0).name());
      eq("custom_wert", h.read().name());                                                   // a value the CAFD doesn't list
      eq("A & B_Byte_1_2", other.name());
      eq(".", s.name());                                                                    // SYSTEM groups keep their own names
      eq(".", sys.name());
    }
  }

  static File packs(String bmw, String transferred, String rejected) throws IOException {
    File u = new File(tmp, "untrimmed" + new Random().nextInt());
    String at = u.getName() + "/";
    if (bmw != null) file(at + "bmw/00007083.tsv.gz", bmw);
    if (transferred != null) file(at + "transferred/00007083.tsv.gz", transferred);
    if (rejected != null) file(at + "transferred/rejected/00007083.tsv.gz", rejected);
    return u;
  }

  static String row(String... cells) { return String.join("\t", Arrays.copyOf(cells, 9)).replace("null", "") + "\n"; }

  static void testLabelsFromPacks() throws Exception {
    for (Make m : both()) labelsFromPacks(m);
  }

  private static void labelsFromPacks(Make m) throws Exception {
    Caf c = m.caf("7083", "34", "85", "8");
    Caf.Group g = m.group(c, "3000"), t = m.group(c, "3010"), p = m.group(c, "3020");
    Caf.Function own = m.fn(g, 0, 0, "00000001b", "01", "00", "01"), versions = m.fn(g, 1, 1, "11111111b", "00", "00", "01"), strange = m.fn(g, 2, 2, "11111111b", "07", "07");
    Caf.Function moved = m.fn(t, 0, 0, "11111111b", "00", "00", "01", "02"), gap = m.fn(t, 1, 1, "11111111b", "00", "00", "01", "05");
    Caf.Function field = m.fn(p, 4, 4, "11111111b", "00", "00", "01"), flag = m.fn(p, 5, 5, "00000001b", "00", "00", "01");
    String hg = Labeller.layoutHash(g.functions()), ht = Labeller.layoutHash(t.functions());
    eq(16, hg.length());
    String bmw = "# comment\n" + row("G", "3000", hg, "", "", "", "", "Licht") + row("F", "3000", hg, "0", "0", "00000001b", "", "OWN_NAME")
        + row("V", "3000", hg, "0", "0", "00000001b", "00", "aus") + row("V", "3000", hg, "0", "0", "00000001b", "01", "an")
        + row("F", "3000", hg, "1", "1", "11111111b", "", "NEWER") + row("W", "3000", hg, "1", "1", "11111111b", "", "NEWER", "035_000_000")
        + row("W", "3000", hg, "1", "1", "11111111b", "", "OLDER", "034_085_001") + row("F", "3000", hg, "2", "2", "11111111b", "", "OTHER_CODES")
        + row("V", "3000", hg, "2", "2", "11111111b", "01", "x")
        + row("F", "3020", "aaaaaaaaaaaaaaaa", "4", "4", "11111111b", "", "BY_FIELD") + row("V", "3020", "aaaaaaaaaaaaaaaa", "4", "4", "11111111b", "01", "ein")
        + row("G", "3020", "*", "", "", "", "", "Sonst");
    String tr = row("G", "3010", ht, "", "", "", "", "Transfer") + row("F", "3010", ht, "0", "0", "11111111b", "", "MOVED") + row("V", "3010", ht, "0", "0", "11111111b", "00", "a")
        + row("V", "3010", ht, "0", "0", "11111111b", "01", "b") + row("V", "3010", ht, "0", "0", "11111111b", "02", "?") + row("F", "3010", ht, "1", "1", "11111111b", "", "GAP")
        + row("V", "3010", ht, "1", "1", "11111111b", "00", "a") + row("F", "3020", "bbbbbbbbbbbbbbbb", "5", "5", "00000001b", "", "FLAG");
    String rej = row("F", "3000", "x", "0", "0", "00000001b", "", "PLUS_NAME", "BMW's own name for this field in this layout is own_name / else");
    Pack pack = Pack.load(packs(bmw, tr, rej), "00007083");
    Labeller.Stats st = Labeller.label(c, c.id(), null, pack);
    eq("CAFD_00007083", c.ecu());
    eq("Licht", g.name());
    eq("OWN_NAME", own.name());
    eq("E-Sys Plus's reference names this field PLUS_NAME", own.comment());
    eq("wert_02 an", own.values().get(1).name());
    eq("wert_02 an", own.read().name());
    eq("OLDER (?)", versions.name());                                                     // no packaged version is this one: the nearest, unproven
    yes(versions.comment().contains("034_085_001"), versions.comment());
    eq("OTHER_CODES (?)", strange.name());                                                // BMW's name, but this CAFD's value isn't in that version
    eq(Pack.VALUES_NOTE, strange.comment());
    eq("Transfer", t.name());
    eq("MOVED (?)", moved.name());
    eq("wert_03 ?", moved.values().get(2).name());
    eq("Transfer_Byte_1", gap.name());                                                    // a transferred name needs a name for every value
    eq("Sonst", p.name());
    eq("BY_FIELD (?)", field.name());
    eq("wert_02 ein", field.values().get(1).name());
    eq("Sonst_Byte_5", flag.name());                                                      // two codes are too few to match by field
    eq(1, st.byField);
    eq(1, st.transferred);
  }

  static void testLabellingAgainStartsFromTheOriginalNames() throws Exception {
    for (Make m : both()) labelAgain(m);
  }

  private static void labelAgain(Make m) throws Exception {
    File defs = new File(tmp, "again");
    file("again/CAFD_00007083_001_002_003.xml", DEF);
    Names n = new Names(defs, null, "G020", null);
    Caf c = m.caf("7083", "1", "2", "3");
    Caf.Function f = m.fn(m.group(c, "3000"), 0, 0, "00000001b", "01", "00", "01");
    yes(n.stale(c), "new");
    yes(n.label(c), "first");
    yes(!n.stale(c) && !n.label(c), "nothing new");
    eq("LIGHT", f.name());
    File d = file("again/CAFD_00007083_001_002_003.xml", DEF.replace("LIGHT", "").replace("what it does", ""));
    yes(d.setLastModified(d.lastModified() + 5000), "time");
    yes(n.stale(c), "changed file");
    yes(n.label(c), "again");
    eq("A & B_Byte_0", f.name());
    eq(null, f.comment());                                                                // the old name's comment is gone too
  }

  static void testContributedDefinitions() throws Exception {
    file("contrib/a/CAFD_00001234.xml", DEF);
    file("contrib/b/cafd_00001234_001_001_001.xml", DEF);
    file("contrib/b/CAFD_00001234_notes.xml", DEF);
    Names n = new Names(new File(tmp, "nodefs"), new File(tmp, "contrib"), "G020", null);
    eq("cafd_00001234_001_001_001.xml", n.file(new Labeller.Id("00001234", "001_001_001")).getName());
    eq("CAFD_00001234.xml", n.file(new Labeller.Id("00001234", "002_000_000")).getName());
    eq(null, n.file(new Labeller.Id("00009999", "002_000_000")));
  }

  static void testPickTakesTheOlderVersionOnATie() {
    Map<String, String[]> c = new TreeMap<>();
    c.put("A", new String[] { "003_000_000" });
    c.put("B", new String[] { "001_000_000" });
    eq("B", Pack.pick(c, "A", "002_000_000").name);
    eq(true, Pack.pick(c, "A", "003_000_000").proven);
    eq("C", Pack.pick(c, "C", "002_000_000").name);
    eq(true, Pack.pick(null, "D", "x").proven);
  }

  // ---------------------------------------------------------------- tools

  static String srec(char type, String hex) {
    int n = hex.length() / 2 + 1;
    return "S" + type + Text.hex2(n) + hex + "00\r\n";                                       // the checksum isn't looked at
  }

  static void testCompareNcd() throws Exception {
    String head = srec('0', "0000" + "00007083" + "010203" + "00");
    File a = file("a.ncd", head + srec('2', "300000" + "05FF") + srec('2', "300010" + "AA")), b = file("b.ncd", head + srec('2', "300000" + "04FF"));
    CompareNcd.Ncd n = CompareNcd.parse(a);
    eq("CAFD_00007083_001_002_003", n.id.tag());
    eq(17, n.groups.get("3000").length);
    eq(-1, n.groups.get("3000")[5]);
    eq("05", CompareNcd.extract(n.groups.get("3000"), 0, 0, "11111111b"));
    eq("01", CompareNcd.extract(n.groups.get("3000"), 0, 0, "00000100b"));
    eq("05FF", CompareNcd.extract(n.groups.get("3000"), 0, 1, "11111111b"));
    eq(null, CompareNcd.extract(n.groups.get("3000"), 1, 2, "11111111b"));
    file("cmp/CAFD_00007083_001_002_003.xml", DEF);
    CompareNcd.Result r = new CompareNcd(new Names(new File(tmp, "cmp"), null, "G020", null)).compare(a, b, s -> { });
    eq(2, r.rows.size());
    eq(1, r.differ);
    eq("wert_02 an", r.rows.get(0).a.label);
    eq("wert_01 aus", r.rows.get(0).b.label);
    File out = new File(tmp, "diff.tsv");
    CompareNcd.write(r, out);
    List<String> l = Files.readAllLines(out.toPath(), StandardCharsets.UTF_8);
    eq(6, l.size());
    eq("changed\t00007083\t3000\tA & B\tLIGHT\t0\t0\t00000001b\t01\twert_02 an\t00\twert_01 aus", l.get(5));
    try { CompareNcd.parse(file("no.ncd", "hello\n")); yes(false, "not an NCD"); } catch (IllegalArgumentException e) { /* right */ }
  }

  static void testCheatSheets() throws Exception {
    file("sheets/community-cheatsheets/One.xml", "<FDL><cafd id=\"7083\" author=\"me\"><code description=\"Light on\"><group id=\"3000\"><function start=\"0\" mask=\"01\" comment=\"c\"> an </function>"
        + "</group></code><code><group id=\"3000\"><function start=\"0\" end=\"0\" mask=\"01\">0x00</function><function start=\"9\" end=\"9\" mask=\"FF\">01</function></group></code>"
        + "<code description=\"empty\"/></cafd></FDL>");
    file("sheets/CAFD_00000001.xml", DEF);
    file("sheets/untrimmed/x.xml", "<FDL><cafd id=\"1\"><code><group id=\"1\"><function start=\"0\">1</function></group></code></cafd></FDL>");
    Map<String, List<CheatSheet.Code>> s = CheatSheet.loadSheets(new File(tmp, "sheets"), null);
    eq(Collections.singleton("00007083"), s.keySet());
    List<CheatSheet.Code> l = s.get("00007083");
    eq(2, l.size());
    eq("community (GPL-3.0)", l.get(0).kind);
    eq("an", l.get(0).steps.get(0).value);
    eq("(no description)", l.get(1).description);

    for (Make m : both()) checkSheets(m, l);
  }

  private static void checkSheets(Make m, List<CheatSheet.Code> l) throws Exception {
    l.get(0).steps.get(0).value = "an";
    Caf c = m.caf("7083", "1", "2", "3");
    Caf.Function f = m.fn(m.group(c, "3000"), 0, 0, "00000001b", "00", "00", "01");
    Labeller.label(c, c.id(), Def.load(file("def2.xml", DEF)), null);
    CheatSheet.Index x = new CheatSheet.Index();
    CheatSheet.Hit h = new CheatSheet.Hit();
    h.function = f;
    h.group = "";
    x.functions.put("3000|0|0|00000001b", h);
    eq(CheatSheet.Status.OK, CheatSheet.check(x, l.get(0)).status);                          // by value name
    eq("01", CheatSheet.check(x, l.get(0)).checks.get(0).hex);
    CheatSheet.Entry e = CheatSheet.check(x, l.get(1));
    eq(CheatSheet.Status.PARTIAL, e.status);
    eq(CheatSheet.Status.SET, e.checks.get(0).status);
    eq(CheatSheet.Status.NO_FUNCTION, e.checks.get(1).status);
    l.get(0).steps.get(0).value = "03";
    eq(CheatSheet.Status.CUSTOM, CheatSheet.check(x, l.get(0)).status);
    l.get(0).steps.get(0).value = "blinkt";
    eq(CheatSheet.Status.BAD, CheatSheet.check(x, l.get(0)).status);
  }

  static void testSheetValues() {
    eq("045244", CheatSheet.sheetHex("04, 52, 44"));
    eq("0405", CheatSheet.sheetHex("4 5"));
    eq("07", CheatSheet.sheetHex("0x07"));
    eq(null, CheatSheet.sheetHex("nicht_aktiv"));
    eq("nicht_aktiv", CheatSheet.valueName("wert_02 nicht_aktiv [default]"));
    eq("nicht_aktiv", CheatSheet.normName(" Nicht  aktiv "));
    eq("00 00 00 00 00 00 ... (9 bytes)", CheatSheet.showHex("000000000000000000"));
  }

  static void testFaChecks() throws Exception {
    file("fa/typekeys.tsv.gz", "h\n8888\tG020\tG20\t330i\tSEDAN\tUSA\tAWD\tB46\tK1\t2\tI\n");
    file("fa/codes.tsv.gz", "h\n205\tSA\tAutomatic\tK1:GEAR:strict\n2TB\tSA\tSport automatic\tK1:GEAR:strict\n322\tSA\tComfort access\n");
    file("fa/series.tsv.gz", "h\nG020\tSA\t205 2TB 322\nG020\tHO\tHO01\n");
    file("fa/options.tsv.gz", "h\n1\t999\tS\n2\t205\tS\t201903\t202207\n2\t2TB\tO\n3\t322\tS\n");
    FaTables t = new FaTables(new File(tmp, "fa"));
    FaTables.Order o = new FaTables.Order();
    o.series = "G020";
    o.typeKey = "8888";
    o.timeCriteria = "0720";
    o.sa.add("205");
    eq("202007", o.month());
    FaTables.Result r = t.check(o);
    eq("All codes fit 8888 in 07/2020.", r.items.get(1).text);
    o.sa.add("2TB");
    o.sa.add("322");
    o.ho.add("HO99");
    r = t.check(o);
    eq("conflicts with 2TB", r.codes.get("205").text);
    eq("not offered for 8888", r.codes.get("322").text);
    eq(FaTables.Level.WARN, r.codes.get("HO99").level);
    yes(r.items.stream().anyMatch(i -> i.text.startsWith("Conflict: only one GEAR option at a time")), "conflict");
    o.sa.clear();
    o.timeCriteria = "0118";
    r = t.check(o);
    yes(r.items.stream().anyMatch(i -> i.text.contains("outside 8888's production (03/2019–07/2022)")), "production");
    o.typeKey = "ZZZZ";
    eq(FaTables.Level.BAD, t.check(o).items.get(0).level);
  }

  static void testPsdzDataNewerThanESys() {
    yes(FaHelper.dataTooNew(new Exception("C019", new RuntimeException(new NoSuchMethodError("shouldGatherKisExplainInfo")))), "KIS calls what this E-Sys doesn't have");
    yes(!FaHelper.dataTooNew(new Exception("C019", new RuntimeException("no such type key"))), "another problem");
  }

  /** E-Sys 3.x's vehicle order: read, changed, compared (25.x's needs an E-Sys, agent/test/Live does it) */
  @SuppressWarnings("unchecked")
  static void testVehicleOrdersOfESys3() throws Exception {
    TFaList l = bean(TFaList.class);
    for (String key : new String[] { "8888", "9999" }) {
      TFzgAuftrag.StandardFAType s = bean(TFzgAuftrag.StandardFAType.class, "SaCodes", bean(TStandardFA.SaCodesType.class), "HoCodes", bean(TStandardFA.HoCodesType.class),
          "ECodes", bean(TStandardFA.ECodesType.class));
      s.setSeries("G020");
      s.setTypeKey(key);
      s.setTimeCriteria("0720");
      s.getSaCodes().getSaCode().addAll(Arrays.asList("2TB ", "205"));
      s.getECodes().getECode().add("E1");
      THeader h = bean(THeader.class);
      h.setVinLong("WBA0000000" + "0000001");
      l.getId().add(bean(TFaList.Id.class, "Fa", bean(TFzgAuftrag.class, "Header", h, "StandardFA", s)));
    }
    Orders o = new Orders3.Kind3().of(l);
    eq(null, new Orders3.Kind3().of("something else"));
    eq(2, o.orders().size());
    Orders.Order second = o.orders().get(1);
    eq(1, o.orders().indexOf(second));                                                       // the same order of E-Sys, seen again
    yes(!o.orders().get(0).equals(second), "another order");
    eq("G020", second.series());
    eq(17, second.vin().length());
    FaTables.Order x = second.read();
    eq("9999 0720 [205, 2TB] [] [E1]", x.typeKey + " " + x.timeCriteria + " " + x.sa + " " + x.ho + " " + x.e);
    x.sa.remove("2TB");
    x.ho.add("HO01");
    x.timeCriteria = "";
    second.write(x);
    TStandardFA f = ((TFaList.Id) l.getId().get(1)).getFa().getStandardFA();
    eq(Arrays.asList("205"), f.getSaCodes().getSaCode());
    eq(Arrays.asList("HO01"), f.getHoCodes().getHoCode());
    eq("0720", f.getTimeCriteria());                                                         // an empty date leaves E-Sys's
    eq(2, ((TFaList.Id) l.getId().get(0)).getFa().getStandardFA().getSaCodes().getSaCode().size());
    eq("", new Orders3.OrderOf(bean(TFaList.Id.class)).read().typeKey);                      // an entry without an FA
  }

  @SuppressWarnings("unchecked")
  static void testVehicleProfileOfESys3() throws Exception {
    file("fp/G020/FP_G030.xml", "<Fp><Category val=\"5\" name=\"Engine\"><Crit val=\"70000\" name=\"B46\"/><Crit val=\"2\" name=\"\"/></Category></Fp>");
    TFzgProfil.HeaderType h = bean(TFzgProfil.HeaderType.class);
    h.setMainSeries("G030");
    TCategory c = bean(TCategory.class), other = bean(TCategory.class);
    c.setVal((short) 5);
    other.setVal((short) 6);
    TCategory.CritType k = bean(TCategory.CritType.class), unnamed = bean(TCategory.CritType.class);
    k.setVal(70000);
    unnamed.setVal(2);
    c.getCrit().addAll(Arrays.asList(k, unnamed));
    TFzgProfil.StandardFPType s = bean(TFzgProfil.StandardFPType.class);
    s.getCat().addAll(Arrays.asList(c, other));
    Profile p = new Profile3.Kind3().of(bean(TFzgProfil.class, "Header", h, "StandardFP", s));
    Names n = new Names(new File(tmp, "fp/G020"), null, "G020", null);
    yes(n.stale(p) && n.label(p), "labelled");
    yes(!n.stale(p) && !n.label(p), "nothing new");
    eq("Engine Engine", c.getName() + " " + c.getNameEN());
    eq("B46 B46", k.getName() + " " + k.getNameEN());
    eq(null, unnamed.getName());
    eq(null, other.getName());
  }

  /** The names of the classes tell {@link LinkCheck} which E-Sys versions they're for. */
  /** E-Sys's editor for a value with long labels (issue 40): the drop-down list has to be in the row, not below it. */
  static void testLongValueLabelsCanBeEdited() throws Exception {
    String[] shorter = { "aktiv", "nicht_aktiv" };
    String[] longer = { "wert_01 anzeige_kmh [default]",
        "wert_06 autom_anzeige_bei_nicht_aktiver_pia_einheit_wegstrecke [!(TK#3490 | TK#3488) & !(US & !SA838 | SA812)]" };
    java.awt.Rectangle[] stock = editRow(longer, 1600, false), wide = editRow(longer, 1600, true), narrow = editRow(longer, 500, true);
    yes(stock[0].intersection(stock[1]).isEmpty(), "E-Sys alone doesn't show the list (the reason for EditRow)");
    yes(wide[0].contains(wide[1]) && wide[1].width > 400 && wide[2].width == wide[1].width, "the whole list is in the row: " + wide[1] + " in " + wide[0]);
    yes(narrow[0].contains(narrow[1]) && narrow[3].x + narrow[3].width <= 500, "it ends where the window ends: " + narrow[3]);
    eq(Arrays.toString(editRow(shorter, 1600, false)), Arrays.toString(editRow(shorter, 1600, true)));   // what fits stays as E-Sys made it
  }

  /** the row (at 0, 0), the list in it, the list's own size before, and the row's place in the tree */
  private static java.awt.Rectangle[] editRow(String[] entries, int treeWidth, boolean fixed) throws Exception {
    java.awt.Rectangle[] r = new java.awt.Rectangle[4];
    javax.swing.JTree tree = new javax.swing.JTree(new javax.swing.tree.DefaultMutableTreeNode("value"));
    javax.swing.JComboBox<String> list = new javax.swing.JComboBox<>(entries);
    javax.swing.JPanel row = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      // as ValidatingTreeCellEditor.getCheckBox does it
      int w = 0;
      for (String s : entries) w = Math.max(w, javax.swing.SwingUtilities.computeStringWidth(list.getFontMetrics(list.getFont()), s));
      list.setPreferredSize(new java.awt.Dimension(w + 20, 16));
      r[2] = new java.awt.Rectangle(list.getPreferredSize());
      row.add(new javax.swing.JLabel("icon"));
      row.add(list);
      row.setPreferredSize(new java.awt.Dimension(400, 16));
      tree.setSize(treeWidth, 300);
      if (fixed) tree.addContainerListener(new EditRow());
      tree.add(row);
      row.setBounds(40, 20, 400, 16);
      row.doLayout();
    });
    javax.swing.SwingUtilities.invokeAndWait(() -> { r[0] = new java.awt.Rectangle(row.getSize()); r[1] = list.getBounds(); r[3] = row.getBounds(); });
    return r;
  }

  private static SwNames softwareNames() throws Exception {
    SwNames n = new SwNames();
    n.load(file("sw/sw_names.tsv.gz", "# header\n00009C9D\tG20_B46B20O1_AWD_USA\n00004295\tBootloader B48 [DME]\n0000FD13\tANC G66 / ANC NB5\nFFFFFFF1\tlast\n"));
    return n;
  }

  static void testSoftwareNames() throws Exception {
    SwNames n = softwareNames();
    eq("SWFK_00009C9D_070_130_010 [G20_B46B20O1_AWD_USA]", n.named("SWFK_00009C9D_070_130_010", true));
    eq("swfk_00009c9d.bin.070_130_010 [G20_B46B20O1_AWD_USA]", n.named("swfk_00009c9d.bin.070_130_010", true));
    eq("BTLD_00004295_001_045_001 [Bootloader B48 [DME]]", n.named("BTLD_00004295_001_045_001", true));
    eq("ID=00009C9D [G20_B46B20O1_AWD_USA]", n.named("ID=00009C9D", true));    // the TAL editor
    eq(null, n.named("ID=00009C9D", false));                                     // an SVT: its parent row has the name
    eq("SwDeploy_SWFK_00009C9D_070_130_010 [G20_B46B20O1_AWD_USA]", n.named("SwDeploy_SWFK_00009C9D_070_130_010", false));
    eq("SWFL_FFFFFFF1_001_000_000 [last]", n.named("SWFL_FFFFFFF1_001_000_000", true));
    for (String other : new String[] { "SWFL_00009C9E_001_000_000", "CAF [CAFD_00009C9D]", "ID=tl_1", "ID=00009C9D0", "SGBM_00009C9D_001_000_000", "DiagAddress=40", "", "DME" })
      eq(null, n.named(other, true));
    eq(null, new SwNames().named("SWFK_00009C9D_070_130_010", true));                  // the table isn't loaded (yet)
  }

  /** A tree draws all rows with one label: a name may only be on its own row, once, whatever row came before. */
  static void testSoftwareNamesInATree() throws Exception {
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      try {
        String[] rows = { "DME", "SWFK_00009C9D_070_130_010", "SWFK_00009C9D_070_130_010", "SWFL_00000001_001_000_000", "BTLD_00004295_001_045_001", "Bootloader B48 [DME]" };
        javax.swing.tree.DefaultMutableTreeNode root = new javax.swing.tree.DefaultMutableTreeNode("SVT");
        for (String t : rows) root.add(new javax.swing.tree.DefaultMutableTreeNode(t));
        javax.swing.JTree tree = new javax.swing.JTree(root);
        int before = tree.getPathBounds(tree.getPathForRow(2)).width;
        softwareNames().watch(tree);
        yes(tree.getPathBounds(tree.getPathForRow(2)).width > before + 50, "the row is measured with its name");
        for (int again = 0; again < 2; again++) {
          Random order = new Random(7);
          for (int k = 0; k < 400; k++) {
            int i = order.nextInt(rows.length);
            Object node = root.getChildAt(i);
            String drawn = ((javax.swing.JLabel) tree.getCellRenderer().getTreeCellRendererComponent(tree, node, false, false, true, i + 1, false)).getText();
            eq(i == 1 || i == 2 ? rows[i] + " [G20_B46B20O1_AWD_USA]" : i == 4 ? rows[i] + " [Bootloader B48 [DME]]" : rows[i], drawn);
            eq(rows[i], node.toString());                                       // only on the screen
          }
          tree.setCellRenderer(new javax.swing.tree.DefaultTreeCellRenderer()); // E-Sys may set its own one later
        }
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    });
  }

  static void testLinkCheckKnowsWhichClassesAnESysNeeds() {
    eq(true, LinkCheck.applies("openlauncher/agent/Caf3$GroupOf.class", true));
    eq(false, LinkCheck.applies("openlauncher/agent/Caf3.class", false));
    eq(true, LinkCheck.applies("Orders25$Kind25.class", false));
    eq(false, LinkCheck.applies("Psdz25.class", true));
    eq(true, LinkCheck.applies("openlauncher/agent/Esys$V3.class", false));
    eq(true, LinkCheck.applies("openlauncher/agent/Labeller.class", true));
  }

  static void testBackupComparesByMeaning() {
    String a = "<faList xmlns=\"x\"><id noActivated=\"1\"><fa a=\"1\" b=\"2\"><header date=\"1\"/><sa>205</sa></fa></id></faList>";
    String b = "<n:faList xmlns:n=\"x\">\n <n:id noActivated=\"2\"><n:fa b=\"2\" a=\"1\"><n:header date=\"9\"/><n:sa> 205 </n:sa></n:fa></n:id></n:faList>";
    yes(Backup.same(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)), "same");
    yes(!Backup.same(a.getBytes(StandardCharsets.UTF_8), b.replace("205", "206").getBytes(StandardCharsets.UTF_8)), "different");
    yes(!Backup.same("broken".getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)), "broken");
  }

  // ---------------------------------------------------------------- the gateway

  /** A car: gateway 10 and modules 29 and 40. 29 has two faults, answers late once ("response pending"), 40 has none. */
  static final class FakeCar implements AutoCloseable {
    final ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    volatile boolean cleared;

    FakeCar() throws IOException {
      Thread t = new Thread(() -> {
        try {
          while (true) {
            Socket s = server.accept();
            Thread c = new Thread(() -> { try { serve(s); } catch (IOException e) { /* the tester hung up */ } });
            c.setDaemon(true);
            c.start();
          }
        } catch (IOException e) { /* closed */ }
      });
      t.setDaemon(true);
      t.start();
    }

    private void serve(Socket s) throws IOException {
      DataInputStream in = new DataInputStream(s.getInputStream());
      OutputStream out = s.getOutputStream();
      while (true) {
        byte[] b = new byte[in.readInt()];
        int ctrl = in.readUnsignedShort();
        in.readFully(b);
        if (ctrl != 1) continue;
        String uds = Text.hex(Arrays.copyOfRange(b, 2, b.length));
        int to = b[1] & 0xFF;
        requests.add(Text.hex2(to) + " " + uds);
        frame(out, 2, b);                                                                    // the gateway's acknowledge
        frame(out, 0x12, new byte[] { 0, (byte) 0xF4 });                                     // is the tester alive?
        for (int m : to == 0xDF ? new int[] { 0x10, 0x29, 0x40 } : new int[] { to }) {
          if (m == 0x29 && uds.startsWith("1902")) frame(out, 1, reply(m, "7F1978"));
          String r = uds.equals("22F186") ? "62F18601" : uds.startsWith("1902") ? (m == 0x29 && !cleared ? "5902FF" + "480692" + "09" + "D90401" + "08" : m == 0x10 ? "7F1911" : "5902FF")
              : uds.equals("14FFFFFF") ? "54" : uds.equals("31010F06") ? "71010F06" : "7F0011";
          if (uds.equals("14FFFFFF")) { if (to == 0xDF && m == 0x40) continue; cleared = true; }     // 40 only answers when it's asked directly
          frame(out, 1, reply(m, r));
        }
      }
    }

    static byte[] reply(int from, String hex) {
      byte[] b = new byte[2 + hex.length() / 2];
      b[0] = (byte) from;
      b[1] = (byte) 0xF4;
      for (int i = 0; i < hex.length() / 2; i++) b[2 + i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
      return b;
    }

    static void frame(OutputStream o, int ctrl, byte[] body) throws IOException {
      ByteArrayOutputStream b = new ByteArrayOutputStream();
      DataOutputStream d = new DataOutputStream(b);
      d.writeInt(body.length);
      d.writeShort(ctrl);
      d.write(body);
      o.write(b.toByteArray());
      o.flush();
    }

    @Override public void close() throws IOException { server.close(); }
  }

  static void testFaultsAreReadAndCleared() throws Exception {
    file("data/dtc/faults.tsv.gz", "h\n29\t480692\tBrake|Bremse\tOther|\n");
    file("data/dtc/modules.tsv.gz", "h\n29\tDSC|\n");
    java.util.Locale.setDefault(java.util.Locale.ENGLISH);
    Dtc d = new Dtc(null, new File(tmp, "data"));
    try (FakeCar car = new FakeCar()) {
      try (Dtc.Car c = Dtc.connect(Arrays.asList("127.0.0.1:1", "tcp://127.0.0.1:" + car.server.getLocalPort()), 1)) {
        eq(Arrays.asList(0x10, 0x29, 0x40), c.addrs);
        Dtc.Module m = d.read(c.session, 0x29);
        eq(2, m.faults.size());
        eq("480692 present Brake [Other]", m.faults.get(0).code + " " + m.faults.get(0).state + " " + m.faults.get(0).text + " " + m.faults.get(0).others);
        eq("D90401 stored ", m.faults.get(1).code + " " + m.faults.get(1).state + " " + m.faults.get(1).text);
        eq("refused (7F1911)", d.read(c.session, 0x10).error);
        eq(0, d.read(c.session, 0x40).faults.size());
        eq("DSC", d.moduleTitle(0x29));
        Dtc.Cleared x = Dtc.clear(c.session, c.addrs, true);
        eq(3, x.count);
        eq(0, x.silent.size() + x.refused.size());
        eq(0, d.read(c.session, 0x29).faults.size());
        yes(car.requests.contains("40 14FFFFFF") && !car.requests.contains("29 14FFFFFF"), "asked directly only where no answer came");
        yes(car.requests.contains("10 31010F06"), "info memory");
      }
    }
  }

  static void testGatewayAddresses() {
    eq("169.254.1.2:6801", Hsfz.address("tcp://169.254.1.2").toString());
    eq("10.0.0.1:6811", Hsfz.address("10.0.0.1:6811").toString());
    eq(null, Hsfz.address("  "));
  }
}
