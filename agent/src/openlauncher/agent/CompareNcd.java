package openlauncher.agent;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.io.File;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.DefaultListSelectionModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/** Compare NCD: two NCD files side by side with names, differences in red, and the differences as a TSV file. */
final class CompareNcd {
  private final Names names;

  CompareNcd(Names names) { this.names = names; }

  // ---------------------------------------------------------------- NCD files

  /** the coding data of an NCD file: datagroup address -> its bytes (-1: not in the file) */
  static final class Ncd {
    Labeller.Id id;
    final Map<String, int[]> groups = new TreeMap<>();
  }

  /** NCD files are Motorola S-records: S0 has the CAFD id and version, S1-S3 the data (datagroup address * 256 + offset). */
  static Ncd parse(File f) throws Exception {
    Ncd n = new Ncd();
    for (String raw : Files.readAllLines(f.toPath(), StandardCharsets.ISO_8859_1)) {
      String line = raw.trim();
      if (line.length() < 4 || line.charAt(0) != 'S') continue;
      char type = line.charAt(1);
      int count = Integer.parseInt(line.substring(2, 4), 16);
      if (line.length() < 4 + 2 * count) throw new IllegalArgumentException("cut-off line in " + f);
      int[] body = new int[count];
      for (int k = 0; k < count; k++) body[k] = Integer.parseInt(line.substring(4 + 2 * k, 6 + 2 * k), 16);
      if (type == '0') {
        if (count - 1 - 2 >= 7) {
          StringBuilder id = new StringBuilder();
          for (int k = 2; k < 6; k++) id.append(Text.hex2(body[k]));
          n.id = new Labeller.Id(id.toString(), Text.pad3(body[6]) + "_" + Text.pad3(body[7]) + "_" + Text.pad3(body[8]));
        }
        continue;
      }
      if (type < '1' || type > '3') continue;
      int alen = type - '0' + 1;
      long addr = 0;
      for (int k = 0; k < alen; k++) addr = addr * 256 + body[k];
      int off = (int) (addr & 0xFF), len = count - 1 - alen;
      String g = Text.pad(Long.toHexString(addr >> 8), 4);
      int[] buf = n.groups.getOrDefault(g, new int[0]);
      if (buf.length < off + len) {
        int had = buf.length;
        buf = Arrays.copyOf(buf, off + len);
        Arrays.fill(buf, had, buf.length, -1);
        n.groups.put(g, buf);
      }
      System.arraycopy(body, alen, buf, off, Math.max(0, len));
    }
    if (n.id == null) throw new IllegalArgumentException("not an NCD file (no S0 header with the CAFD id): " + f);
    return n;
  }

  /** A function's value as hex: a masked single byte gives the shifted field value, anything else the raw bytes. Null: not in the data. */
  static String extract(int[] buf, int start, int end, String mask) {
    if (buf == null || start < 0 || end >= buf.length || end < start) return null;
    for (int i = start; i <= end; i++) if (buf[i] < 0) return null;
    if (start == end && mask.length() > 1 && mask.endsWith("b")) {
      int m;
      try { m = Integer.parseInt(mask.substring(0, mask.length() - 1), 2); } catch (NumberFormatException e) { m = 0xFF; }
      if (m != 0xFF && m != 0) return Text.hex2((buf[start] & m) >> Integer.numberOfTrailingZeros(m));
    }
    StringBuilder sb = new StringBuilder();
    for (int i = start; i <= end; i++) sb.append(Text.hex2(buf[i]));
    return sb.toString();
  }

  // ---------------------------------------------------------------- the comparison

  static final class Side {
    String addr, group, name, mask, hex, label, comment;
    int start, end;
  }

  static final class Row {
    Side a, b;
    String status;

    Side any() { return a != null ? a : b; }
  }

  static final class Result {
    File f1, f2;
    Ncd n1, n2;
    Def d1, d2;
    final List<Row> rows = new ArrayList<>();
    int differ;
  }

  /** The definition for a CAFD version: the workspace's file, else built now, else a contributed one. */
  private Def definition(Labeller.Id id, Consumer<String> status) throws Exception {
    if (!names.ownFile(id).exists() && names.onDemand != null) {
      status.accept("Building the definition for " + id + " ...");
      try {
        names.onDemand.buildNow(id);
        Log.log("Compare NCD: built the definition for " + id);
      } catch (Throwable e) {
        Log.log("Compare NCD: no definition for " + id + ": " + Log.why(e));
      }
    }
    return names.load(names.file(id));
  }

  /** One side's functions by "address|start|end|mask". Without a definition, every byte of every datagroup is a row. */
  private static Map<String, Side> side(Ncd n, Def def) {
    Map<String, Side> rows = new HashMap<>();
    if (def != null) {
      for (Map.Entry<String, Def.Group> g : def.groups.entrySet()) {
        for (Def.Function f : g.getValue().functions) {
          Side s = new Side();
          s.addr = g.getKey(); s.group = g.getValue().name; s.name = f.name; s.start = f.start; s.end = f.end; s.mask = f.mask; s.comment = f.comment;
          s.hex = extract(n.groups.get(s.addr), f.start, f.end, f.mask);
          s.label = s.hex == null ? "" : f.values.getOrDefault(s.hex, "(custom value)");
          rows.put(key(s), s);
        }
      }
    } else {
      for (Map.Entry<String, int[]> g : n.groups.entrySet()) {
        for (int i = 0; i < g.getValue().length; i++) {
          if (g.getValue()[i] < 0) continue;
          Side s = new Side();
          s.addr = g.getKey(); s.group = ""; s.name = "byte " + i; s.start = s.end = i; s.mask = "11111111b"; s.comment = ""; s.label = "";
          s.hex = Text.hex2(g.getValue()[i]);
          rows.put(key(s), s);
        }
      }
    }
    return rows;
  }

  private static String key(Side s) { return s.addr + "|" + Text.pad3(s.start) + "|" + Text.pad3(s.end) + "|" + s.mask; }

  Result compare(File f1, File f2, Consumer<String> status) throws Exception {
    Result r = new Result();
    r.f1 = f1; r.f2 = f2;
    r.n1 = parse(f1); r.n2 = parse(f2);
    r.d1 = definition(r.n1.id, status);
    r.d2 = r.n1.id.tag().equals(r.n2.id.tag()) ? r.d1 : definition(r.n2.id, status);
    Map<String, Side> a = side(r.n1, r.d1), b = side(r.n2, r.d2);
    for (Map.Entry<String, Side> e : a.entrySet()) {
      Row row = new Row();
      row.a = e.getValue();
      row.b = b.remove(e.getKey());
      row.status = row.b == null ? "only1" : java.util.Objects.equals(row.a.hex, row.b.hex) ? "same" : "changed";
      r.rows.add(row);
    }
    for (Side s : b.values()) { Row row = new Row(); row.b = s; row.status = "only2"; r.rows.add(row); }
    r.rows.sort(Comparator.<Row>comparingLong(x -> Text.isHex(x.any().addr) ? Long.parseLong(x.any().addr, 16) : -1).thenComparingInt(x -> x.any().start)
        .thenComparingInt(x -> x.any().end).thenComparing(x -> x.any().mask));
    for (Row row : r.rows) if (!row.status.equals("same")) r.differ++;
    return r;
  }

  /**
   * The differences as TSV: '#' header lines (files, CAFDs), then one row per differing function. Opens in Excel or any editor and is easy to read back
   * in (a status column and the same cafd/address/start/end/mask keys as names\*.tsv).
   */
  static void write(Result r, File out) throws Exception {
    StringBuilder sb = new StringBuilder("\uFEFF");
    line(sb, "# Open CAFD Map NCD diff (" + new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date()) + ")");
    line(sb, "# ncd1", r.f1.getPath(), r.n1.id.tag(), clean(r.d1 == null ? "" : r.d1.ecu));
    line(sb, "# ncd2", r.f2.getPath(), r.n2.id.tag(), clean(r.d2 == null ? "" : r.d2.ecu));
    line(sb, "# status: changed = both have the function, values differ; only1 / only2 = the function exists in one CAFD version only");
    line(sb, "status", "cafd_id", "address", "group", "function", "start", "end", "mask", "hex1", "value1", "hex2", "value2");
    for (Row x : r.rows) {
      if (x.status.equals("same")) continue;
      Side s = x.any();
      line(sb, x.status, r.n1.id.cafd, s.addr, clean(s.group), clean(s.name), String.valueOf(s.start), String.valueOf(s.end), s.mask,
          x.a == null ? "" : clean(x.a.hex), x.a == null ? "" : clean(x.a.label), x.b == null ? "" : clean(x.b.hex), x.b == null ? "" : clean(x.b.label));
    }
    try (Writer w = new OutputStreamWriter(Files.newOutputStream(out.toPath()), StandardCharsets.UTF_8)) { w.write(sb.toString()); }
  }

  private static void line(StringBuilder sb, String... cells) { sb.append(String.join("\t", cells)).append("\r\n"); }

  private static String clean(String s) { return s == null ? "" : s.replaceAll("[\\t\\r\\n]+", " "); }

  // ---------------------------------------------------------------- the view

  private static final Color RED_BG = new Color(0xFD, 0xE2, 0xE0), RED_FG = new Color(0xB4, 0x23, 0x18);
  private static final String[] COLUMNS = { "Group", "Function", "Byte / mask", "Hex", "Value" };

  private Result result;
  private List<Row> view = Collections.emptyList();

  private String cell(Row row, int side, int col) {
    Side r = side == 1 ? row.a : row.b, any = row.any();
    switch (col) {
      case 0: return any.addr + (any.group.isEmpty() ? "" : "  " + any.group);
      case 1: return r != null ? r.name : side == 1 ? "(not in NCD 1's CAFD)" : "(not in NCD 2's CAFD)";
      case 2: return any.start + (any.end > any.start ? "-" + any.end : "") + "  " + any.mask;
      case 3: return r == null ? "" : r.hex == null ? "(missing)" : r.hex;
      default: return r == null ? "" : r.label;
    }
  }

  private AbstractTableModel model(int side) {
    return new AbstractTableModel() {
      @Override public int getRowCount() { return view.size(); }

      @Override public int getColumnCount() { return COLUMNS.length; }

      @Override public String getColumnName(int c) { return COLUMNS[c]; }

      @Override public Object getValueAt(int r, int c) { return cell(view.get(r), side, c); }
    };
  }

  private JTable table(AbstractTableModel m, int side) {
    JTable t = new JTable(m);
    DefaultTableCellRenderer base = new DefaultTableCellRenderer();
    t.setDefaultRenderer(Object.class, (table, v, sel, foc, row, col) -> {
      Component c = base.getTableCellRendererComponent(table, v, sel, foc, row, col);
      Row x = row < view.size() ? view.get(row) : null;
      boolean mark = x != null && !x.status.equals("same") && (side == 2 || x.status.equals("only1"));
      if (!sel) {
        c.setBackground(mark ? RED_BG : table.getBackground());
        c.setForeground(mark ? RED_FG : table.getForeground());
      }
      Side s = x == null ? null : side == 1 ? x.a : x.b;
      base.setToolTipText(s == null || Text.blank(s.comment) ? null : s.comment);
      return c;
    });
    t.setFillsViewportHeight(true);
    int[] widths = { 190, 330, 110, 90, 260 };
    for (int i = 0; i < widths.length; i++) t.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    return t;
  }

  private static JPanel titled(JScrollPane sp, JLabel title) {
    JPanel p = new JPanel(new BorderLayout());
    title.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
    p.add(title, BorderLayout.NORTH);
    p.add(sp, BorderLayout.CENTER);
    return p;
  }

  private static String title(Ncd n, Def d, File f) {
    return "<html><b>" + (d == null ? "" : Text.html(d.ecu) + "  ") + n.id + "</b>  " + Text.html(f.getName())
        + (d != null ? "" : "  <font color='#b42318'>(no definition: raw bytes)</font>") + "</html>";
  }

  JComponent build() {
    JPanel root = new JPanel(new BorderLayout(0, 6));
    root.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
    JPanel top = new JPanel(new GridBagLayout());
    top.setBorder(BorderFactory.createTitledBorder(Props.tr("Compare Net Coding Data (Open CAFD Map)", "比较净编码数据（Open CAFD Map）")));
    JTextField f1 = new JTextField(), f2 = new JTextField();
    JButton b1 = new JButton("..."), b2 = new JButton("...");
    b1.setToolTipText("Pick NCD 1");
    b2.setToolTipText("Pick NCD 2");
    b1.addActionListener(e -> choose(root, f1));
    b2.addActionListener(e -> choose(root, f2));
    JButton compare = new JButton(Props.tr("Compare", "比较")), clear = new JButton(Props.tr("Clear", "清空")), save = new JButton(Props.tr("Save diff", "保存差异"));
    JCheckBox onlyDiff = new JCheckBox(Props.tr("Differences only", "仅显示差异"), true);
    save.setEnabled(false);
    top.add(new JLabel(Props.tr("NCD File 1:", "NCD 文件 1：")), Ui.cell(0, 0, 0, 1));
    top.add(f1, Ui.cell(1, 0, 1, 1));
    top.add(b1, Ui.cell(2, 0, 0, 1));
    top.add(compare, fill(Ui.cell(3, 0, 0, 1)));
    top.add(onlyDiff, Ui.cell(4, 0, 0, 1));
    top.add(new JLabel(Props.tr("NCD File 2:", "NCD 文件 2：")), Ui.cell(0, 1, 0, 1));
    top.add(f2, Ui.cell(1, 1, 1, 1));
    top.add(b2, Ui.cell(2, 1, 0, 1));
    top.add(clear, fill(Ui.cell(3, 1, 0, 1)));
    top.add(save, fill(Ui.cell(4, 1, 0, 1)));
    JLabel info = new JLabel(" ");
    top.add(info, Ui.cell(0, 2, 1, 5));
    root.add(top, BorderLayout.NORTH);

    // one row model behind two tables: NCD 1 left, NCD 2 right, selected and scrolled together
    AbstractTableModel m1 = model(1), m2 = model(2);
    JTable t1 = table(m1, 1), t2 = table(m2, 2);
    DefaultListSelectionModel sel = new DefaultListSelectionModel();
    t1.setSelectionModel(sel);
    t2.setSelectionModel(sel);
    JScrollPane s1 = new JScrollPane(t1), s2 = new JScrollPane(t2);
    s2.getVerticalScrollBar().setModel(s1.getVerticalScrollBar().getModel());
    JLabel l1 = new JLabel("NCD 1"), l2 = new JLabel("NCD 2");
    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, titled(s1, l1), titled(s2, l2));
    split.setResizeWeight(0.5);
    root.add(split, BorderLayout.CENTER);

    Runnable refresh = () -> {
      view = new ArrayList<>();
      if (result != null) for (Row r : result.rows) if (!onlyDiff.isSelected() || !r.status.equals("same")) view.add(r);
      m1.fireTableDataChanged();
      m2.fireTableDataChanged();
    };
    onlyDiff.addActionListener(e -> refresh.run());
    clear.addActionListener(e -> {
      f1.setText("");
      f2.setText("");
      result = null;
      refresh.run();
      info.setText(" ");
      l1.setText("NCD 1");
      l2.setText("NCD 2");
      save.setEnabled(false);
    });
    compare.addActionListener(e -> {
      File a = new File(f1.getText().trim()), b = new File(f2.getText().trim());
      if (!a.isFile() || !b.isFile()) { info.setText("Pick two NCD files first."); return; }
      compare.setEnabled(false);
      info.setText("Comparing ...");
      Ui.background("Compare", () -> {
        Result got = null;
        Throwable err = null;
        try { got = compare(a, b, msg -> Ui.later(() -> info.setText(msg))); } catch (Throwable x) { err = x; }
        Result r = got;
        Throwable x = err;
        Ui.later(() -> {
          compare.setEnabled(true);
          if (r == null) {
            info.setText("Error: " + Log.why(x));
            Log.log("Compare NCD error: " + Log.why(x));
            return;
          }
          result = r;
          refresh.run();
          l1.setText(title(r.n1, r.d1, r.f1));
          l2.setText(title(r.n2, r.d2, r.f2));
          info.setText((r.n1.id.cafd.equals(r.n2.id.cafd) ? "" : "Different CAFDs (" + r.n1.id.cafd + " vs " + r.n2.id.cafd + "): only datagroups both share line up.  ")
              + r.differ + " of " + r.rows.size() + " " + (r.d1 != null || r.d2 != null ? "functions" : "bytes") + " differ.");
          save.setEnabled(true);
          Log.log("Compare NCD: " + a.getName() + " vs " + b.getName() + ": " + r.differ + " difference(s)");
        });
      });
    });
    save.addActionListener(e -> {
      Result r = result;
      if (r == null) return;
      String name = "NCD_diff_" + r.n1.id.cafd + "_" + r.n1.id.version + "_vs_" + (r.n2.id.cafd.equals(r.n1.id.cafd) ? "" : r.n2.id.cafd + "_") + r.n2.id.version + ".tsv";
      JFileChooser fc = new JFileChooser(r.f1.getParentFile());
      fc.setSelectedFile(new File(r.f1.getParentFile(), name));
      fc.setFileFilter(new FileNameExtensionFilter("Tab-separated text (*.tsv)", "tsv"));
      if (fc.showSaveDialog(root) != JFileChooser.APPROVE_OPTION) return;
      File out = fc.getSelectedFile();
      if (!out.getName().toLowerCase(Locale.ROOT).endsWith(".tsv")) out = new File(out.getPath() + ".tsv");
      try {
        write(r, out);
        info.setText("Saved " + r.differ + " difference(s) to " + out);
      } catch (Exception x) {
        info.setText("Could not save: " + x);
      }
    });
    return root;
  }

  private static GridBagConstraints fill(GridBagConstraints c) {
    c.fill = GridBagConstraints.HORIZONTAL;
    return c;
  }

  private static void choose(JComponent parent, JTextField target) {
    File dir = target.getText().isEmpty() ? Props.dir("cafdir") : new File(target.getText()).getParentFile();
    JFileChooser fc = new JFileChooser(dir != null && dir.exists() ? dir : null);
    fc.setFileFilter(new FileNameExtensionFilter("NCD files (*.ncd)", "ncd"));
    if (fc.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) target.setText(fc.getSelectedFile().getPath());
  }
}
