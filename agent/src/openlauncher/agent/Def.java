package openlauncher.agent;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** A definition file ({@code CAFD_<id>_<version>.xml}): the names OpenLauncher built for one CAFD version, or a contributed one. */
final class Def {
  static final class Value {
    final String code, label;

    Value(String code, String label) { this.code = code; this.label = label; }
  }

  static final class Function {
    String name, mask, comment;
    int start, end;
    /** hex code -> label (the first one wins) */
    final Map<String, String> values = new HashMap<>();
    /** position in the CAF's value list -> label; generated files carry it, because one code can appear in several values */
    Value[] byIdx = NONE;

    private static final Value[] NONE = { };
  }

  static final class Group {
    String name;
    final List<Function> functions = new ArrayList<>();
  }

  String ecu = "ECU";
  /** made by "Build definitions" (exact fields), not by hand */
  boolean generated;
  final Map<String, Group> groups = new HashMap<>();

  static Def load(File f) throws Exception {
    Def d = new Def();
    parse(f, new DefaultHandler() {
      private Group group;
      private Function fn;
      private boolean root = true;

      @Override public void startElement(String uri, String local, String tag, Attributes a) {
        if (root) {
          root = false;
          if (!Text.blank(a.getValue("ecu"))) d.ecu = a.getValue("ecu");
          d.generated = "2".equals(a.getValue("schemaVersion"));
        } else if (tag.equals("Value")) {
          if (fn != null) value(fn, a);
        } else if (tag.equals("Function")) {
          if (group == null) return;
          fn = new Function();
          fn.name = text(a, "name");
          fn.start = Text.number(a.getValue("start"));
          fn.end = Text.number(a.getValue("end"));
          fn.mask = Text.normMask(Text.blank(a.getValue("mask")) ? "FF" : a.getValue("mask"));
          fn.comment = text(a, "comment");
          group.functions.add(fn);
        } else if (tag.equals("Group")) {
          group = new Group();
          group.name = text(a, "name");
          d.groups.put(text(a, "id").toUpperCase(Locale.ROOT), group);
        }
      }

      @Override public void endElement(String uri, String local, String tag) {
        if (tag.equals("Function")) fn = null;
        else if (tag.equals("Group")) group = null;
      }
    });
    return d;
  }

  private static void value(Function fn, Attributes a) {
    String code = text(a, "code").toUpperCase(Locale.ROOT), label = text(a, "label");
    if (label.isEmpty()) return;
    int idx = Text.number(a.getValue("idx"));
    if (idx >= 0 && idx < 65536) {
      if (idx >= fn.byIdx.length) fn.byIdx = java.util.Arrays.copyOf(fn.byIdx, Math.max(idx + 1, Math.min(65536, fn.byIdx.length * 2)));
      fn.byIdx[idx] = new Value(code, label);
    }
    if (!code.isEmpty()) fn.values.putIfAbsent(code, label);
  }

  static String text(Attributes a, String name) {
    String v = a.getValue(name);
    return v == null ? "" : v;
  }

  /** SAX with the JRE's own parser: E-Sys has several XML parsers on its classpath, and looking one up reads through all its jars. */
  static void parse(File f, DefaultHandler h) throws Exception {
    SAXParserFactory pf;
    try {
      pf = SAXParserFactory.newInstance("com.sun.org.apache.xerces.internal.jaxp.SAXParserFactoryImpl", null);
    } catch (Throwable e) {
      pf = SAXParserFactory.newInstance();
    }
    pf.newSAXParser().parse(f, new DefaultHandler() {
      @Override public void startElement(String u, String l, String q, Attributes a) throws SAXException { h.startElement(u, l, q, a); }

      @Override public void endElement(String u, String l, String q) throws SAXException { h.endElement(u, l, q); }

      @Override public void characters(char[] c, int s, int n) throws SAXException { h.characters(c, s, n); }

      /** definition files and cheat sheets have no use for external files: never fetch any */
      @Override public org.xml.sax.InputSource resolveEntity(String pub, String sys) { return new org.xml.sax.InputSource(new java.io.StringReader("")); }
    });
  }

  /** The definition for exactly this field: same bytes and mask, with the allowances hand-made files need. */
  static Function match(Def d, Group g, int start, int end, String mask, int functionsInGroup) {
    if (g == null) return null;
    Function byPos = null;
    int n = 0;
    for (Function c : g.functions) {
      if (c.start != start || c.end != end) continue;
      if (c.mask.equals(mask)) return c;
      byPos = c;
      n++;
    }
    // hand-made files without real masks: a unique start/end is enough. Generated files are exact, so never for them.
    if (n == 1 && !d.generated) return byPos;
    return functionsInGroup == 1 && g.functions.size() == 1 ? g.functions.get(0) : null;
  }
}
