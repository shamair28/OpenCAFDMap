package openlauncher.agent;

import com.bmw.esys.commons.format.IFormat;
import com.bmw.esys.commons.format.SimpleEnumerationFormat;
import com.bmw.esys.commons.format.TValueFormat;
import com.bmw.esys.domain.jaxb.caf1.Caf1;
import com.bmw.esys.domain.jaxb.caf1.TData;
import com.bmw.esys.domain.jaxb.caf1.TDatagroup;
import com.bmw.esys.domain.jaxb.caf1.TFunction;
import com.bmw.esys.domain.jaxb.caf1.TInterpretations;
import com.bmw.esys.gui.AbstractView;
import com.bmw.esys.gui.component.AttributeWrapper;
import com.bmw.esys.gui.component.DefaultValidatingTreeNode;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Cheat Sheet: E-Sys's own FDL Editor on the left, community and local cheat sheets on the right, each entry checked against the CAFD version open in
 * the editor.
 * <pre>
 *   Go to   selects the entry's function in the FDL tree.
 *   Apply   picks the entry's value in the FDL editor through E-Sys's own setValue, exactly like choosing it from the value list by hand. Only the
 *           editor's open NCD changes; saving and coding stay with E-Sys and the user.
 * </pre>
 */
final class CheatSheet {
  private static final Color GREEN = new Color(0x0B, 0x7A, 0x3E), BLUE = new Color(0x2A, 0x5D, 0xA8), ORANGE = new Color(0xB5, 0x5A, 0x00),
      RED = new Color(0xB4, 0x23, 0x18);

  /** in the order entries are listed */
  enum Status {
    OK("✓ compatible", GREEN), CUSTOM("✎ custom value", ORANGE), PARTIAL("◐ partly compatible", ORANGE), SET("● already set", BLUE),
    BAD("✗ not for this version", RED), NO_FUNCTION("✗ not in this version", RED), NO_VALUE("✗ value not in this version", RED);

    final String text;
    final Color color;

    Status(String text, Color color) { this.text = text; this.color = color; }
  }

  // ---------------------------------------------------------------- cheat sheets

  static final class Step {
    String addr, mask, value, comment;
    int start, end;
  }

  static final class Code {
    String sheet, kind, author, description;
    final List<Step> steps = new ArrayList<>();
  }

  /** CAFD id -> entries; null until the first CAFD is checked */
  private Map<String, List<Code>> sheets;

  private static final class NotASheet extends SAXException { }

  private static void readSheet(File f, String kind, Map<String, List<Code>> into) throws Exception {
    String sheet = f.getName().replaceAll("(?i)\\.xml$", "");
    Def.parse(f, new DefaultHandler() {
      private boolean root = true;
      private String cafd, author, addr;
      private Code code;
      private Step step;
      private final StringBuilder text = new StringBuilder();

      @Override public void startElement(String uri, String local, String tag, Attributes a) throws SAXException {
        if (root) {
          root = false;
          if (!tag.equals("FDL")) throw new NotASheet();
        } else if (tag.equals("cafd")) {
          cafd = Text.pad(Def.text(a, "id"), 8);
          if (cafd.length() != 8 || !Text.isHex(cafd)) cafd = null;
          author = Text.blank(a.getValue("author")) ? sheet : a.getValue("author");
        } else if (tag.equals("code") && cafd != null) {
          code = new Code();
          code.sheet = sheet;
          code.kind = kind;
          code.author = author;
          code.description = Text.blank(a.getValue("description")) ? "(no description)" : a.getValue("description");
        } else if (tag.equals("group")) {
          addr = Def.text(a, "id").toUpperCase(Locale.ROOT);
        } else if (tag.equals("function") && code != null && addr != null) {
          int start = Text.number(a.getValue("start")), end = Text.number(a.getValue("end"));
          if (start < 0) return;
          step = new Step();
          step.addr = addr;
          step.start = start;
          step.end = end < 0 ? start : end;
          step.mask = Text.normMask(Text.blank(a.getValue("mask")) ? "FF" : a.getValue("mask"));
          step.comment = Def.text(a, "comment");
          text.setLength(0);
        }
      }

      @Override public void characters(char[] c, int s, int n) { if (step != null) text.append(c, s, n); }

      @Override public void endElement(String uri, String local, String tag) {
        if (tag.equals("function") && step != null) {
          step.value = text.toString().trim();
          code.steps.add(step);
          step = null;
        } else if (tag.equals("group")) {
          addr = null;
        } else if (tag.equals("code") && code != null) {
          if (!code.steps.isEmpty()) into.computeIfAbsent(cafd, k -> new ArrayList<>()).add(code);
          code = null;
        }
      }
    });
  }

  private static void files(File dir, boolean deep, List<File> into) {
    File[] kids = dir.listFiles();
    if (kids == null) return;
    Arrays.sort(kids);
    for (File k : kids) {
      if (k.getName().toLowerCase(Locale.ROOT).endsWith(".xml")) into.add(k);
      else if (deep && !k.getName().equals("untrimmed") && k.isDirectory()) files(k, true, into);
    }
  }

  /** every FDL cheat sheet under definitions\ (community-cheatsheets and contributed ones) and in the user's own folder */
  static Map<String, List<Code>> loadSheets(File contributed, File local) {
    Map<String, List<Code>> out = new HashMap<>();
    List<File> shared = new ArrayList<>(), own = new ArrayList<>();
    if (contributed != null) files(contributed, true, shared);
    if (local != null) files(local, false, own);
    int n = 0;
    for (int i = 0; i < shared.size() + own.size(); i++) {
      File f = i < shared.size() ? shared.get(i) : own.get(i - shared.size());
      String kind = i >= shared.size() ? "local" : f.getParentFile().getName().equals("community-cheatsheets") ? "community (GPL-3.0)" : "contributed";
      try {
        readSheet(f, kind, out);
        n++;
      } catch (NotASheet e) {
        // a definition file
      } catch (Exception e) {
        Log.log("Cheat Sheet: skipped " + f.getName() + ": " + e);
      }
    }
    Log.log("Cheat Sheet: " + n + " sheets loaded (" + out.size() + " CAFD ids)");
    return out;
  }

  // ---------------------------------------------------------------- the CAFD open in the FDL editor

  static final class Hit {
    DefaultValidatingTreeNode node;
    TFunction function;
    String group;
  }

  static final class Index {
    Labeller.Id id;
    String ecu;
    /** "address|start|end|mask" -> where it is in the tree */
    final Map<String, Hit> functions = new HashMap<>();
  }

  private static DefaultValidatingTreeNode child(TreeNode n, int i) {
    TreeNode c = n.getChildAt(i);
    return c instanceof DefaultValidatingTreeNode ? (DefaultValidatingTreeNode) c : null;
  }

  static Index index(JTree tree) {
    Index x = new Index();
    TreeNode root = (TreeNode) tree.getModel().getRoot();
    Caf1 caf = (Caf1) TreeWatch.document(tree);
    x.id = Labeller.Id.of(caf);
    x.ecu = caf.getSweHeader() == null ? "" : String.valueOf(caf.getSweHeader().getEcuName());
    for (int i = 0; i < root.getChildCount(); i++) {
      DefaultValidatingTreeNode data = child(root, i);
      if (data == null || !(data.getUserObjectNoWrapper() instanceof TData)) continue;
      for (int d = 0; d < data.getChildCount(); d++) {
        DefaultValidatingTreeNode gn = child(data, d);
        if (gn == null || !(gn.getUserObjectNoWrapper() instanceof TDatagroup)) continue;
        TDatagroup g = (TDatagroup) gn.getUserObjectNoWrapper();
        String addr = String.valueOf(g.getAddress()).toUpperCase(Locale.ROOT);
        for (int c = 0; c < gn.getChildCount(); c++) {
          TreeNode list = gn.getChildAt(c);
          for (int k = 0; k < list.getChildCount(); k++) {
            DefaultValidatingTreeNode fn = child(list, k);
            if (fn == null || !(fn.getUserObjectNoWrapper() instanceof TFunction)) continue;
            Hit h = new Hit();
            h.node = fn;
            h.function = (TFunction) fn.getUserObjectNoWrapper();
            h.group = g.getName() == null ? "" : g.getName();
            x.functions.put(addr + "|" + Labeller.start(h.function) + "|" + Labeller.end(h.function) + "|" + Labeller.mask(h.function), h);
          }
        }
      }
    }
    return x;
  }

  private static final Pattern VALUE_LABEL = Pattern.compile("^\\*?\\s*wert_\\d+\\s+(.*?)(\\s*\\[[^\\]]*\\])?$");
  private static final Pattern BYTE_LIST = Pattern.compile("[0-9A-Fa-f]{1,2}([\\s,;]+[0-9A-Fa-f]{1,2})+");

  /** BMW / community value name from a label: "wert_02 nicht_aktiv [default]" -> "nicht_aktiv" */
  static String valueName(String label) {
    String l = label == null ? "" : label;
    Matcher m = VALUE_LABEL.matcher(l);
    return m.find() ? m.group(1) : l.replaceAll("\\s*\\[[^\\]]*\\]$", "");
  }

  static String normName(String s) {
    return (s == null ? "" : s).toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", "_").replaceAll("^_|_$", "");
  }

  /** A cheat sheet value as hex: "07", "0x07", or a byte list like "04, 52, 44" (whole records such as Lmm1). Null: it's a value name (aktiv, ...). */
  static String sheetHex(String v) {
    String t = v == null ? "" : v.trim();
    if (BYTE_LIST.matcher(t).matches()) {
      StringBuilder sb = new StringBuilder();
      for (String b : t.split("[\\s,;]+")) sb.append(b.length() < 2 ? "0" + b : b);
      return sb.toString().toUpperCase(Locale.ROOT);
    }
    if (t.regionMatches(true, 0, "0x", 0, 2)) t = t.substring(2);
    return Text.isHex(t) ? t.toUpperCase(Locale.ROOT) : null;
  }

  /** Long values (whole records) are shown shortened: "04 52 44 64 00 00 ... (252 bytes)" */
  static String showHex(String hex) {
    if (hex.length() <= 16) return hex;
    return hex.substring(0, 12).replaceAll("(..)", "$1 ") + "... (" + hex.length() / 2 + " bytes)";
  }

  static final class Check {
    Step step;
    Hit hit;
    TFunction.CondParam value;
    Status status = Status.NO_FUNCTION;
    String name = "", current = "", target, hex, customHex;
  }

  /** one cheat sheet step against the open CAFD */
  static Check check(Index ix, Step s) {
    Check r = new Check();
    r.step = s;
    r.target = s.value;
    r.hit = ix.functions.get(s.addr + "|" + s.start + "|" + s.end + "|" + s.mask);
    if (r.hit == null) return r;
    TFunction f = r.hit.function;
    r.name = f.getName() == null ? "" : f.getName();
    TInterpretations read = f.getInterpretation();
    String cur = read == null ? "" : Labeller.hex(read.getValues());
    r.current = showHex(cur) + (read == null || Text.blank(read.getParamName()) ? "" : "  " + read.getParamName());
    String hex = sheetHex(s.value), want = normName(s.value);
    if (f.getCondParam() != null) {
      for (TFunction.CondParam p : f.getCondParam()) {
        String h = Labeller.hex(p.getValues()), n = p.getParamName() == null ? "" : p.getParamName();
        if (hex != null ? Text.pad(hex, h.length()).equals(h) : normName(valueName(n)).equals(want) || normName(n).equals(want)) {
          r.value = p;
          r.hex = h;
          break;
        }
      }
    }
    if (r.value != null) {
      r.target = showHex(r.hex) + "  " + r.value.getParamName();
      r.status = r.hex.equals(cur) ? Status.SET : Status.OK;
      return r;
    }
    if (hex == null) { r.status = Status.NO_VALUE; return r; }
    // a raw value that isn't one of the function's values: applied through E-Sys's raw value field (Werte=)
    int bytes = s.end - s.start + 1;
    if (s.end > s.start && hex.length() != bytes * 2) {
      r.status = Status.NO_VALUE;
      r.target = showHex(hex) + "  (" + hex.length() / 2 + " bytes, the function has " + bytes + ")";
      return r;
    }
    r.customHex = s.end > s.start ? hex : Text.pad(hex, Math.max(2, cur.length()));
    r.target = showHex(r.customHex) + "  (custom value)";
    r.status = r.customHex.equals(cur) ? Status.SET : Status.CUSTOM;
    return r;
  }

  static final class Entry {
    Code code;
    final List<Check> checks = new ArrayList<>();
    Status status;
  }

  static Entry check(Index ix, Code code) {
    Entry e = new Entry();
    e.code = code;
    int n = code.steps.size(), set = 0, bad = 0, custom = 0;
    for (Step s : code.steps) {
      Check c = check(ix, s);
      e.checks.add(c);
      if (c.status == Status.SET) set++;
      else if (c.status == Status.CUSTOM) custom++;
      else if (c.status != Status.OK) bad++;
    }
    e.status = bad == n ? Status.BAD : set == n ? Status.SET : bad > 0 ? Status.PARTIAL : custom > 0 && custom == n - set ? Status.CUSTOM : Status.OK;
    return e;
  }

  // ---------------------------------------------------------------- Apply

  /** the node of the read value ("Ausgelesen") whose field has this kind of format */
  private static DefaultMutableTreeNode valueNode(DefaultValidatingTreeNode function, Class<? extends IFormat> format) {
    for (int i = 0; i < function.getChildCount(); i++) {
      DefaultValidatingTreeNode c = child(function, i);
      if (c == null || !(c.getUserObjectNoWrapper() instanceof TInterpretations)) continue;
      for (int j = 0; j < c.getChildCount(); j++) {
        if (!(c.getChildAt(j) instanceof DefaultMutableTreeNode)) continue;
        DefaultMutableTreeNode n = (DefaultMutableTreeNode) c.getChildAt(j);
        if (n.getUserObject() instanceof AttributeWrapper && format.isInstance(((AttributeWrapper) n.getUserObject()).getFormat())) return n;
      }
    }
    return null;
  }

  private static TreePath select(JTree tree, DefaultMutableTreeNode node) {
    TreePath path = new TreePath(node.getPath());
    tree.expandPath(path.getParentPath());
    tree.setSelectionPath(path);
    return path;
  }

  /** Chooses the step's value in the FDL editor: the same call E-Sys makes when the value is picked from its drop-down list. */
  static void apply(Esys esys, JTree tree, Check r) throws Exception {
    DefaultMutableTreeNode node = valueNode(r.hit.node, SimpleEnumerationFormat.class);
    if (node == null) throw new IllegalStateException("no value selector for " + r.name);
    String name = r.value.getParamName();
    for (TFunction.CondParam p : r.hit.function.getCondParam())
      if (p != r.value && name.equals(p.getParamName()) && !Labeller.hex(p.getValues()).equals(r.hex))
        throw new IllegalStateException("two values of " + r.name + " share the name '" + name + "'; pick it by hand");
    TreePath path = select(tree, node);
    esys.setFdlValue(node.getUserObject(), name);
    ((DefaultTreeModel) tree.getModel()).nodeChanged(node);
    tree.scrollPathToVisible(path);
  }

  /**
   * A custom value: sets the raw value field (Werte=) with text E-Sys parses with its own format, like an edit by hand. The parsed value is checked byte
   * for byte before it's set.
   */
  static void applyCustom(Esys esys, JTree tree, Check r) throws Exception {
    DefaultMutableTreeNode node = valueNode(r.hit.node, TValueFormat.class);
    if (node == null) throw new IllegalStateException("no raw value field for " + r.name);
    AttributeWrapper w = (AttributeWrapper) node.getUserObject();
    IFormat format = w.getFormat();
    // write the value the way this format writes values (same separator between bytes)
    String sample = format.format(w.getValue());
    Matcher m = Pattern.compile("[0-9A-Fa-f]{2}([^0-9A-Fa-f]+)[0-9A-Fa-f]{2}").matcher(sample == null ? "" : sample);
    String text = null;
    for (String sep : new String[] { m.find() ? m.group(1) : "", " ", "", ", " }) {
      String t = r.customHex.replaceAll("(..)(?!$)", "$1" + Matcher.quoteReplacement(sep));
      try {
        Object v = format.parseObject(t);
        if (v instanceof com.bmw.esys.domain.jaxb.caf1.TValue && Labeller.hex((com.bmw.esys.domain.jaxb.caf1.TValue) v).equals(r.customHex)) { text = t; break; }
      } catch (Exception e) {
        // not this separator
      }
    }
    if (text == null) throw new IllegalStateException("E-Sys did not accept the value for " + r.name);
    TreePath path = select(tree, node);
    esys.setFdlValue(w, text);
    if (!Labeller.hex(r.hit.function.getInterpretation().getValues()).equals(r.customHex)) throw new IllegalStateException("E-Sys did not take the value for " + r.name);
    DefaultTreeModel model = (DefaultTreeModel) tree.getModel();
    TreeNode parent = node.getParent();
    for (int k = 0; k < parent.getChildCount(); k++) model.nodeChanged(parent.getChildAt(k));
    model.nodeChanged(parent);
    tree.scrollPathToVisible(path);
  }

  // ---------------------------------------------------------------- the pane

  private final Esys esys;
  private final Runnable selectOurBar;
  private JSplitPane split;

  private JTree tree;
  private Index index;
  private List<Entry> entries = Collections.emptyList(), view = Collections.emptyList();
  private Entry selected;

  private final JLabel info = new JLabel(), detail = new JLabel(" "), status = new JLabel(" ");
  private JComboBox<String> show, sheetBox;
  private JTextField search;
  private JTable entryTable, stepTable;
  private AbstractTableModel entryModel, stepModel;

  CheatSheet(Esys esys, TreeWatch trees, Runnable selectOurBar) {
    this.esys = esys;
    this.selectOurBar = selectOurBar;
    // follow what the FDL editor has open: E-Sys filled or emptied a tree, or it got new names
    trees.listeners.add(t -> {
      if (split != null && split.getLeftComponent() != null && SwingUtilities.isDescendingFrom(t, split.getLeftComponent())) Ui.later(this::follow);
    });
  }

  JComponent view() { return split; }

  static JTree findTree(Component c) {
    if (c instanceof JTree && TreeWatch.document((JTree) c) instanceof Caf1) return (JTree) c;
    if (c instanceof Container) {
      for (Component k : ((Container) c).getComponents()) {
        JTree t = findTree(k);
        if (t != null) return t;
      }
    }
    return null;
  }

  private static AbstractTableModel model(String[] columns, java.util.function.IntSupplier rows, java.util.function.BiFunction<Integer, Integer, Object> cell) {
    return new AbstractTableModel() {
      @Override public int getRowCount() { return rows.getAsInt(); }

      @Override public int getColumnCount() { return columns.length; }

      @Override public String getColumnName(int c) { return columns[c]; }

      @Override public Object getValueAt(int r, int c) { return cell.apply(r, c); }
    };
  }

  private static JTable table(AbstractTableModel m, IntFunction<Status> status) {
    JTable t = new JTable(m);
    DefaultTableCellRenderer base = new DefaultTableCellRenderer();
    t.setDefaultRenderer(Object.class, (table, v, sel, foc, row, col) -> {
      Component c = base.getTableCellRendererComponent(table, v, sel, foc, row, col);
      if (!sel) c.setForeground(col == 0 ? status.apply(row).color : table.getForeground());
      return c;
    });
    t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    return t;
  }

  private JPanel pane() {
    JPanel p = new JPanel(new BorderLayout(0, 4));
    p.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
    p.setMinimumSize(new Dimension(320, 100));
    JPanel head = new JPanel(new GridBagLayout());
    head.setBorder(BorderFactory.createTitledBorder(Props.tr("Cheat sheets (Open CAFD Map)", "速查表（Open CAFD Map）")));
    show = new JComboBox<>(new String[] { "Compatible", "All for this CAFD" });
    sheetBox = new JComboBox<>();
    search = new JTextField();
    JButton refresh = new JButton(Props.tr("Refresh", "刷新"));
    head.add(info, Ui.cell(0, 0, 1, 4));
    head.add(new JLabel(Props.tr("Show:", "显示：")), Ui.cell(0, 1, 0, 1));
    head.add(show, Ui.cell(1, 1, 0, 1));
    head.add(new JLabel(Props.tr("Sheet:", "速查表：")), Ui.cell(2, 1, 0, 1));
    head.add(sheetBox, Ui.cell(3, 1, 1, 1));
    head.add(new JLabel(Props.tr("Search:", "搜索：")), Ui.cell(0, 2, 0, 1));
    head.add(search, Ui.cell(1, 2, 1, 2));
    head.add(refresh, Ui.cell(3, 2, 0, 1));
    p.add(head, BorderLayout.NORTH);

    entryModel = model(new String[] { "Status", "Description", "Sheet" }, () -> view.size(), (r, c) -> {
      Entry e = view.get(r);
      return c == 0 ? e.status.text : c == 1 ? e.code.description : e.code.sheet;
    });
    stepModel = model(new String[] { "Status", "Group", "Function", "Byte / mask", "Current", "Target", "Sheet comment" },
        () -> selected == null ? 0 : selected.checks.size(), (r, c) -> {
          Check x = selected.checks.get(r);
          Step s = x.step;
          switch (c) {
            case 0: return x.status.text;
            case 1: return s.addr + (x.hit != null && !x.hit.group.isEmpty() ? "  " + x.hit.group : "");
            case 2: return x.name.isEmpty() ? "-" : x.name;
            case 3: return s.start + (s.end > s.start ? "-" + s.end : "") + "  " + s.mask;
            case 4: return x.current;
            case 5: return x.target;
            default: return s.comment;
          }
        });
    entryTable = table(entryModel, r -> view.get(r).status);
    int[] widths = { 130, 330, 110 };
    for (int i = 0; i < widths.length; i++) entryTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    stepTable = table(stepModel, r -> selected.checks.get(r).status);
    JButton go = new JButton(Props.tr("Go to", "转到")), apply = new JButton(Props.tr("Apply", "应用"));
    go.setToolTipText("Select this function in the FDL tree (the selected step, or the first one)");
    apply.setToolTipText("Pick these values in the FDL editor (only the open NCD changes; save and code in E-Sys as usual)");
    if (!Props.applyAllowed()) {
      apply.setEnabled(false);
      apply.setToolTipText("Apply is off on E-Sys " + Props.versionText() + ": OpenLauncher wasn't tested with this version. Tick \"Try anyway\" in OpenLauncher and "
          + "restart E-Sys to use it.");
    }
    JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
    actions.add(go);
    actions.add(apply);
    JPanel stepHead = new JPanel(new BorderLayout(4, 2));
    stepHead.add(detail, BorderLayout.CENTER);
    stepHead.add(actions, BorderLayout.EAST);
    stepHead.add(status, BorderLayout.SOUTH);
    JPanel stepPanel = new JPanel(new BorderLayout());
    stepPanel.add(stepHead, BorderLayout.NORTH);
    stepPanel.add(new JScrollPane(stepTable), BorderLayout.CENTER);
    JSplitPane v = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(entryTable), stepPanel);
    v.setResizeWeight(0.6);
    p.add(v, BorderLayout.CENTER);

    entryTable.getSelectionModel().addListSelectionListener(e -> {
      if (e.getValueIsAdjusting()) return;
      int i = entryTable.getSelectedRow();
      selected = i >= 0 && i < view.size() ? view.get(i) : null;
      stepModel.fireTableDataChanged();
      detail.setText(selected == null ? " " : "<html><b>" + Text.html(selected.code.description) + "</b>  (" + Text.html(selected.code.sheet) + ", " + selected.code.kind + ")</html>");
    });
    show.addActionListener(e -> filter());
    sheetBox.addActionListener(e -> filter());
    search.addActionListener(e -> filter());
    refresh.addActionListener(e -> {
      sheets = null;
      tree = null;
      index = null;
      follow();
    });
    go.addActionListener(e -> {
      if (selected == null) { status.setText("Pick an entry first."); return; }
      int i = Math.max(0, stepTable.getSelectedRow());
      Check r = i < selected.checks.size() ? selected.checks.get(i) : null;
      if (r == null || r.hit == null) { status.setText("That function isn't in this CAFD version."); return; }
      TreePath path = new TreePath(r.hit.node.getPath());
      tree.expandPath(path);
      tree.setSelectionPath(path);
      tree.scrollPathToVisible(path);
      status.setText(" ");
    });
    apply.addActionListener(e -> apply());
    noCafd();
    return p;
  }

  private void apply() {
    if (selected == null) { status.setText("Pick an entry first."); return; }
    int done = 0;
    List<String> skipped = new ArrayList<>(), errors = new ArrayList<>();
    for (Check r : selected.checks) {
      if (r.status == Status.OK || r.status == Status.CUSTOM) {
        try {
          if (r.status == Status.OK) apply(esys, tree, r); else applyCustom(esys, tree, r);
          done++;
        } catch (Throwable x) {
          errors.add(r.name + ": " + (x instanceof IllegalStateException ? x.getMessage() : Log.why(x)));
        }
      } else if (r.status != Status.SET) {
        skipped.add((r.name.isEmpty() ? r.step.addr + "/" + r.step.start : r.name) + " (" + r.status.text + ")");
      }
    }
    Log.log("Cheat Sheet: applied '" + selected.code.description + "' (" + selected.code.sheet + "): " + done + " value(s)"
        + (skipped.isEmpty() ? "" : ", skipped " + String.join(", ", skipped)) + (errors.isEmpty() ? "" : ", errors " + String.join("; ", errors)));
    check(true);
    status.setText(done + " value(s) set in the FDL editor" + (skipped.isEmpty() ? "" : ", " + skipped.size() + " skipped")
        + (errors.isEmpty() ? "" : ", " + String.join("; ", errors)) + (done > 0 ? ". Save and code in E-Sys as usual." : ""));
  }

  private void noCafd() {
    info.setText(Props.tr("Load an NCD (or CAF) in the FDL editor on the left.", "请在左侧 FDL 编辑器中加载 NCD（或 CAF）。"));
  }

  private void filter() {
    boolean all = show.getSelectedIndex() == 1;
    Object sheet = sheetBox.getSelectedItem();
    String q = search.getText().toLowerCase(Locale.ROOT);
    List<Entry> v = new ArrayList<>();
    for (Entry e : entries) {
      if (!all && e.status == Status.BAD) continue;
      if (sheet != null && !sheet.equals(ALL_SHEETS) && !sheet.equals(e.code.sheet)) continue;
      if (!q.isEmpty()) {
        StringBuilder text = new StringBuilder(e.code.description).append(' ').append(e.code.sheet);
        for (Check c : e.checks) text.append(' ').append(c.name).append(' ').append(c.step.comment);
        if (!text.toString().toLowerCase(Locale.ROOT).contains(q)) continue;
      }
      v.add(e);
    }
    view = v;
    entryModel.fireTableDataChanged();
    selected = null;
    stepModel.fireTableDataChanged();
    detail.setText(" ");
  }

  private static final String ALL_SHEETS = "All sheets";

  /** Checks the entries against the open CAFD as it is now. */
  private void check(boolean keepSelection) {
    if (index == null) return;
    Code was = keepSelection && selected != null ? selected.code : null;
    index = index(tree);
    List<Entry> l = new ArrayList<>();
    for (Code c : sheets.getOrDefault(index.id.cafd, Collections.emptyList())) l.add(check(index, c));
    l.sort(Comparator.<Entry, Status>comparing(e -> e.status).thenComparing(e -> e.code.description));
    entries = l;
    int fit = 0;
    List<String> names = new ArrayList<>(Collections.singletonList(ALL_SHEETS));
    for (Entry e : l) {
      if (e.status != Status.BAD) fit++;
      if (!names.contains(e.code.sheet)) names.add(e.code.sheet);
    }
    info.setText("<html><b>" + Text.html(index.ecu) + "  " + index.id + "</b>: " + l.size() + " cheat sheet entries, " + fit + " fit this version</html>");
    Object cur = sheetBox.getSelectedItem();
    sheetBox.setModel(new DefaultComboBoxModel<>(names.toArray(new String[0])));
    if (cur != null && names.contains(cur)) sheetBox.setSelectedItem(cur);
    filter();
    for (int i = 0; was != null && i < view.size(); i++) if (view.get(i).code == was) { entryTable.setRowSelectionInterval(i, i); break; }
  }

  /** The FDL editor has another CAFD open (or none), or new names. */
  private void follow() {
    if (split == null || entryTable == null) return;
    JTree t = findTree(split.getLeftComponent());
    if (t == null) {
      tree = null;
      index = null;
      entries = Collections.emptyList();
      status.setText(" ");
      noCafd();
      filter();
      return;
    }
    try {
      boolean same = t == tree && index != null && index.id.tag().equals(Labeller.Id.of((Caf1) TreeWatch.document(t)).tag());
      if (sheets == null) sheets = loadSheets(Props.dir("contrib"), Props.dir("cheatdir"));
      tree = t;
      if (!same) { index = index(t); status.setText(" "); }
      check(same);
    } catch (Throwable e) {
      Log.log("Cheat Sheet: " + Log.why(e));
    }
  }

  // ---------------------------------------------------------------- the view: E-Sys's FDL Editor + the pane

  void open() throws Exception {
    // Is E-Sys's FDL editor view (or our split around it) what's on screen? E-Sys's "current module" isn't enough: one of our tool views (FA Helper,
    // DTC, ...) can be showing while E-Sys still has FDLEditor as its module.
    Object module = esys.modules().get("FDLEditor");
    Component fdl = module == null ? null : (Component) module.getClass().getMethod("getView").invoke(module);
    Component shown = esys.currentView();
    if (split == null || shown != split) {
      if (fdl == null || shown != fdl) {
        if (fdl != null && esys.currentModule().equals("FDLEditor")) {
          // E-Sys is still in its FDL Editor, only covered by one of our views: put its view back as it is (re-opening the module would exit it first and
          // could drop the NCD that's open in it)
          esys.show(fdl);
        } else {
          esys.openModule("FDLEditor", "module.section.editors", new HashMap<String, Object>());
        }
      }
      Component view = esys.currentView();
      if (split == null) {
        split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT);
        split.setResizeWeight(0.6);
        split.setRightComponent(pane());
      }
      if (view != split) {
        AbstractView.replace(view, split);
        split.setLeftComponent(view);
        view.setVisible(true);
        esys.setCurrentView(split);
        split.setDividerLocation(0.6);
      }
    }
    split.setVisible(true);                             // E-Sys hides the view it switches away from
    selectOurBar.run();
    Window w = SwingUtilities.getWindowAncestor(split);
    if (w != null) { w.validate(); w.repaint(); }
    follow();
  }
}
