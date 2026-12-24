package openlauncher.agent;

import com.bmw.esys.domain.fa.FalLogic;
import com.bmw.esys.domain.jaxb.fal.TFaList;
import com.bmw.esys.domain.jaxb.fal.TStandardFA;
import com.bmw.esys.domain.jaxb.svt.TECU;
import com.bmw.esys.domain.jaxb.svt.TProcessClass;
import com.bmw.esys.domain.jaxb.svt.TSVK;
import com.bmw.esys.domain.psdz.PsdzLogic;
import com.bmw.esys.gui.AbstractTreeController;
import com.bmw.esys.gui.DefaultFileHandlingController;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumnModel;
import javax.xml.namespace.QName;
import javax.xml.transform.stream.StreamSource;

/**
 * FA / VO Helper: edit a vehicle order (FA) with option, HO-word and E-word lists, checked as you go against Open CAFD Map's shipped tables (data\fa\)
 * and E-Sys's own PsdZ:
 * <ul>
 * <li>the type key exists;
 * <li>each option is offered for the type key and the build date (ISTA-based lists, or KIS class lists and windows);
 * <li>no two options from the same class (one transmission, one HiFi, ...);
 * <li>Check CAFDs: the target SVT PsdZ calculates for the FA, and which of its CAFDs your PSdZData doesn't have.
 * </ul>
 * Apply hands the edited FA to E-Sys's FA editor (E-Sys marks it changed); saving it and writing it to the car stay in E-Sys, as always. Nothing here
 * writes to the car.
 */
final class FaHelper {
  private static final Color RED = new Color(0xB4, 0x23, 0x18), ORANGE = new Color(0xB5, 0x5A, 0x00), GREY = new Color(0x80, 0x80, 0x88);

  private final Esys esys;
  private final File data;
  private final File faDir;
  private FaTables tables;

  FaHelper(Esys esys, File data) {
    this.esys = esys;
    this.data = new File(data, "fa");
    File home = Props.dir("datadir"), fa = home == null ? null : new File(home, "FA");
    faDir = fa != null && fa.exists() ? fa : null;
  }

  FaTables tables() throws java.io.IOException {
    if (tables == null) tables = new FaTables(data);
    return tables;
  }

  // ---------------------------------------------------------------- the FA E-Sys has open

  /** an FA document in one of E-Sys's modules (Coding's vehicle order, the FA editor) */
  static final class Open {
    FalLogic logic;
    DefaultFileHandlingController files;
    String module;

    String place() {
      String m = module.toLowerCase(Locale.ROOT);
      return m.contains("coding") ? "Coding" : m.contains("fa") ? "FA editor" : module.isEmpty() ? "E-Sys" : module;
    }

    TFaList model() { return (TFaList) logic.getModel(); }

    /** the FA that's active in the list, or its first one */
    TFaList.Id active() {
      TFaList.Id id = logic.getActivatedFa();
      if (id != null) return id;
      TFaList m = model();
      return m == null || m.getId().isEmpty() ? null : m.getId().get(0);
    }
  }

  /** every FA document E-Sys's modules hold, those with an FA in it first */
  static List<Open> open(Esys esys) {
    List<Open> with = new ArrayList<>(), without = new ArrayList<>();
    Set<Object> seen = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    esys.walkModules((o, module) -> {
      if (!(o instanceof AbstractTreeController)) return true;
      Object l = ((AbstractTreeController) o).getLogic();
      if (l instanceof FalLogic && seen.add(l)) {
        Open x = new Open();
        x.logic = (FalLogic) l;
        x.module = module;
        Object fh = Esys.get(o, AbstractTreeController.class, "fileHandling");
        x.files = fh instanceof DefaultFileHandlingController ? (DefaultFileHandlingController) fh : null;
        (x.logic.getModel() != null ? with : without).add(x);
      }
      return true;
    });
    with.addAll(without);
    return with;
  }

  static final Jaxb<TFaList> FA_LIST = new Jaxb<>(TFaList.class, new QName("", "faList"));

  static FaTables.Order read(TFaList.Id id) {
    FaTables.Order o = new FaTables.Order();
    TStandardFA f = id == null || id.getFa() == null ? null : id.getFa().getStandardFA();
    if (f == null) return o;
    if (f.getSeries() != null) o.series = f.getSeries();
    if (f.getTypeKey() != null) o.typeKey = f.getTypeKey();
    if (f.getTimeCriteria() != null) o.timeCriteria = f.getTimeCriteria();
    if (f.getSaCodes() != null) for (String c : f.getSaCodes().getSaCode()) o.sa.add(c.trim());
    if (f.getHoCodes() != null) for (String c : f.getHoCodes().getHoCode()) o.ho.add(c.trim());
    if (f.getECodes() != null) for (String c : f.getECodes().getECode()) o.e.add(c.trim());
    return o;
  }

  /** writes the edited order into an FA */
  static void write(TFaList.Id id, FaTables.Order o) {
    TStandardFA f = id.getFa().getStandardFA();
    f.setTypeKey(o.typeKey);
    if (!o.timeCriteria.isEmpty()) f.setTimeCriteria(o.timeCriteria);
    if (f.getSaCodes() == null) f.setSaCodes(new TStandardFA.SaCodes());
    if (f.getHoCodes() == null) f.setHoCodes(new TStandardFA.HoCodes());
    if (f.getECodes() == null) f.setECodes(new TStandardFA.ECodes());
    put(f.getSaCodes().getSaCode(), o.sa);
    put(f.getHoCodes().getHoCode(), o.ho);
    put(f.getECodes().getECode(), o.e);
  }

  private static void put(List<String> list, Collection<String> codes) {
    list.clear();
    list.addAll(codes);
  }

  // ---------------------------------------------------------------- PsdZ

  static final class Cafd {
    String ecu, id, version;
  }

  private Map<String, List<String>> cafdIndex;

  /** the user's PSdZData: CAFD id -> versions */
  private Map<String, List<String>> cafds() throws Exception {
    if (cafdIndex != null) return cafdIndex;
    Map<String, List<String>> x = new HashMap<>();
    Pattern p = Pattern.compile("(?i)^cafd_([0-9a-f]{8})\\.caf\\.(\\d{3}_\\d{3}_\\d{3})");
    String[] names = Psdz.cafdFolder().list();
    for (String n : names == null ? new String[0] : names) {
      Matcher m = p.matcher(n);
      if (m.find()) x.computeIfAbsent(m.group(1).toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(m.group(2));
    }
    return cafdIndex = x;
  }

  /** the CAFDs of the target SVT PsdZ calculates for an FA at an I-step: "ECU:id" -> CAFD */
  static Map<String, Cafd> targetCafds(TFaList.Id id, String iStep) throws Exception {
    Map<String, Cafd> out = new LinkedHashMap<>();
    for (TECU e : PsdzLogic.getInstance().generateSvtTarget(id, iStep).getStandardSVT().getEcu()) {
      TSVK svk = e.getStandardSVK();
      if (svk == null) continue;
      for (TSVK.PartIdentification p : svk.getPartIdentification()) {
        if (p.getProcessClass() != TProcessClass.CAFD) continue;
        Cafd c = new Cafd();
        c.ecu = String.valueOf(e.getBaseVariant());
        c.id = p.getId().toLowerCase(Locale.ROOT);
        c.version = Text.pad(p.getMainVersion(), 3) + "_" + Text.pad(p.getSubVersion(), 3) + "_" + Text.pad(p.getPatchVersion(), 3);
        out.put(c.ecu + ":" + c.id, c);
      }
    }
    return out;
  }

  static List<String> possibleISteps(TFaList.Id id) throws Exception {
    return Arrays.asList(PsdzLogic.getInstance().getPossibleIStufe(FalLogic.getModelAsPsdz(id)));
  }

  // ---------------------------------------------------------------- the view

  private Open source;
  private TFaList list;
  private TFaList.Id id;
  private FaTables.Order base, order;
  private FaTables.Result result;
  private boolean loading;
  private String psdzHtml = "";

  private JPanel root;
  private final JLabel src = new JLabel(Props.tr("No FA yet: read E-Sys's FA (Coding > Vehicle order) or open an FA file.",
      "还没有 FA：读取 E-Sys 中的 FA（设码 > 车辆订单），或打开 FA 文件。"));
  private final JLabel typeKeyInfo = new JLabel(" "), status = new JLabel(" ");
  private final JButton bCafd = new JButton(Props.tr("Check CAFDs (PsdZ)", "检查 CAFD（PsdZ）")), bApply = new JButton(Props.tr("Apply to E-Sys FA", "应用到 E-Sys FA")),
      bSave = new JButton(Props.tr("Save FA as...", "FA 另存为...")), bRevert = new JButton(Props.tr("Revert", "还原"));
  private JComboBox<String> typeKeyBox, iStepBox;
  private JTextField dateField;
  private JCheckBox only;
  private JEditorPane findings;
  private Column sa, ho, e;
  private Timer timer;

  private static final class RowOf {
    String code, title, note;
    boolean dim;
  }

  private static final String[] COLUMNS = { "", "Code", "Description", "Note" };

  /** one of the three lists */
  private final class Column {
    final String kind, title;
    final JLabel label = new JLabel();
    final JTextField search = new JTextField();
    final JPanel panel = new JPanel(new BorderLayout(0, 2));
    List<RowOf> rows = Collections.emptyList();
    final AbstractTableModel model = new AbstractTableModel() {
      @Override public int getRowCount() { return rows.size(); }

      @Override public int getColumnCount() { return COLUMNS.length; }

      @Override public String getColumnName(int c) { return COLUMNS[c]; }

      @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }

      @Override public boolean isCellEditable(int r, int c) { return c == 0 && order != null; }

      @Override public Object getValueAt(int r, int c) {
        RowOf x = rows.get(r);
        switch (c) {
          case 0: return in(x);
          case 1: return x.code;
          case 2: return x.title;
          default: return finding(x) != null ? finding(x).text : x.note;
        }
      }

      @Override public void setValueAt(Object v, int r, int c) {
        if (Boolean.TRUE.equals(v)) order.codes(kind).add(rows.get(r).code); else order.codes(kind).remove(rows.get(r).code);
        changed();
      }
    };

    private boolean in(RowOf x) { return order != null && order.codes(kind).contains(x.code); }

    private FaTables.Finding finding(RowOf x) { return result != null && in(x) ? result.codes.get(x.code) : null; }

    Column(String kind, String title) {
      this.kind = kind;
      this.title = title;
      label.setText(title);
      JTable t = new JTable(model);
      DefaultTableCellRenderer base = new DefaultTableCellRenderer();
      t.setDefaultRenderer(String.class, (table, v, sel, foc, row, col) -> {
        Component c = base.getTableCellRendererComponent(table, v, sel, foc, row, col);
        RowOf x = row < rows.size() ? rows.get(row) : null;
        FaTables.Finding f = x == null ? null : finding(x);
        if (!sel) {
          c.setForeground(f != null ? f.level == FaTables.Level.BAD ? RED : f.level == FaTables.Level.WARN ? ORANGE : table.getForeground()
              : x != null && x.dim ? GREY : table.getForeground());
        }
        c.setFont(table.getFont().deriveFont(x != null && in(x) ? Font.BOLD : Font.PLAIN));
        base.setToolTipText(f != null ? f.text : x == null || x.note.isEmpty() ? null : x.note);
        return c;
      });
      t.setFillsViewportHeight(true);
      t.setRowHeight(20);
      TableColumnModel cm = t.getColumnModel();
      cm.getColumn(0).setMaxWidth(26);
      cm.getColumn(1).setPreferredWidth(52);
      cm.getColumn(1).setMaxWidth(70);
      cm.getColumn(2).setPreferredWidth(260);
      cm.getColumn(3).setPreferredWidth(140);
      JPanel head = new JPanel(new BorderLayout(4, 0));
      head.add(label, BorderLayout.NORTH);
      head.add(new JLabel(Props.tr("Search", "搜索")), BorderLayout.WEST);
      head.add(search, BorderLayout.CENTER);
      panel.add(head, BorderLayout.NORTH);
      panel.add(new JScrollPane(t), BorderLayout.CENTER);
      search.getDocument().addDocumentListener(Ui.onEdit(FaHelper.this::fill));
    }

    void count() { label.setText("<html><b>" + title + "</b>  " + order.codes(kind).size() + " in this FA</html>"); }

    void fill(FaTables d) throws java.io.IOException {
      Map<String, RowOf> out = new LinkedHashMap<>();
      FaTables.TypeKey t = d.types.get(order.typeKey);
      Map<String, List<FaTables.Offer>> offers = kind.equals("sa") ? d.offers(t) : null;
      String q = search.getText().trim().toLowerCase(Locale.ROOT), elsewhere = "not listed for " + order.typeKey;
      for (String c : order.codes(kind)) add(d, out, q, c, offers == null || !offers.containsKey(c) ? "" : note(offers.get(c)), false);
      if (offers != null) for (Map.Entry<String, List<FaTables.Offer>> o : offers.entrySet()) add(d, out, q, o.getKey(), note(o.getValue()), false);
      if (offers == null || !only.isSelected()) {
        for (String c : d.known(order.series, kind.toUpperCase(Locale.ROOT))) add(d, out, q, c, offers != null ? elsewhere : "", offers != null);
        // every option code in the tables (the FA->FP mapping only lists options the FP uses)
        if (kind.equals("sa")) for (Map.Entry<String, FaTables.Option> o : d.options.entrySet())
          if (o.getKey().length() == 3 && (o.getValue().kind.isEmpty() || o.getValue().kind.contains("SA"))) add(d, out, q, o.getKey(), offers != null ? elsewhere : "", offers != null);
      }
      List<RowOf> l = new ArrayList<>(out.values());
      l.sort((a, b) -> in(a) != in(b) ? (in(a) ? -1 : 1) : a.code.compareTo(b.code));
      rows = l;
      model.fireTableDataChanged();
      count();
    }
  }

  private static void add(FaTables d, Map<String, RowOf> out, String q, String code, String note, boolean dim) {
    if (out.containsKey(code)) return;
    FaTables.Option o = d.options.get(code);
    RowOf r = new RowOf();
    r.code = code;
    r.title = o == null ? "" : o.title;
    r.note = note;
    r.dim = dim;
    if (q.isEmpty() || code.toLowerCase(Locale.ROOT).contains(q) || r.title.toLowerCase(Locale.ROOT).contains(q)) out.put(code, r);
  }

  private static String note(List<FaTables.Offer> l) {
    List<String> p = new ArrayList<>();
    for (FaTables.Offer o : l) {
      String f = o.flag.equals("S") ? "standard" : o.flag.equals("O") ? "optional" : o.flag.equals("T") ? "with type key" : o.flag.equals("C") ? "allowed (class)" : "available";
      p.add(f + (o.from.isEmpty() && o.to.isEmpty() ? "" : " " + FaTables.month(o.from) + "–" + FaTables.month(o.to)));
    }
    return String.join("; ", p);
  }

  private void fill() {
    if (order == null) return;
    try {
      for (Column c : new Column[] { sa, ho, e }) c.fill(tables());
    } catch (Exception x) {
      noTables(x);
    }
  }

  private void noTables(Exception x) {
    status.setText("Open CAFD Map's FA tables are missing (" + data + "): use Check for updates in OpenLauncher.");
    Log.log("FA Helper: tables not loaded: " + x);
  }

  private void render() {
    StringBuilder h = new StringBuilder();
    if (result != null) {
      for (FaTables.Finding f : result.items) {
        String[] s = f.level == FaTables.Level.BAD ? new String[] { "#b42318", "✗" } : f.level == FaTables.Level.WARN ? new String[] { "#b55a00", "▲" }
            : f.level == FaTables.Level.OK ? new String[] { "#0b7a3e", "✓" } : new String[] { "#555560", "•" };
        h.append(item(s[0], s[1] + " " + Text.html(f.text)));
      }
    }
    h.append(psdzHtml);
    findings.setText("<html><body style='font-family:sans-serif;font-size:11px'>" + (h.length() == 0 ? "&nbsp;" : h) + "</body></html>");
    findings.setCaretPosition(0);
  }

  private static String item(String color, String html) { return "<div style='color:" + color + "'>" + html + "</div>"; }

  private void changed() {
    psdzHtml = "";
    timer.restart();
    bApply.setEnabled(source != null);
    for (Column c : new Column[] { sa, ho, e }) c.count();
  }

  private void recheck() {
    if (order == null) return;
    try {
      result = tables().check(order);
    } catch (Exception x) {
      result = new FaTables.Result();
      result.add(FaTables.Level.BAD, "Check failed: " + x);
      Log.log("FA Helper check: " + x);
    }
    fill();
    render();
  }

  /** takes the type key and date from their fields */
  private void current() {
    Object t = typeKeyBox.getEditor().getItem();
    order.typeKey = String.valueOf(t == null ? "" : t).trim().split("\\s+")[0].toUpperCase(Locale.ROOT);
    order.timeCriteria = dateField.getText().trim();
  }

  private static String describe(FaTables.TypeKey t) {
    return t.describe() + "   ·   " + (t.ista() ? "option list from Open CAFD Map's tables" : "KIS class lists only");
  }

  private void show(TFaList newList, TFaList.Id newId, Open from, String label) throws java.io.IOException {
    loading = true;
    try {
      list = newList;
      id = newId;
      source = from;
      base = read(newId);
      order = base.copy();
      FaTables d = tables();
      List<String> keys = new ArrayList<>();
      for (FaTables.TypeKey t : d.types.values()) if (order.series.isEmpty() || t.main.contains(order.series)) keys.add(t.key + "  " + t.describe());
      Collections.sort(keys);
      typeKeyBox.setModel(new DefaultComboBoxModel<>(keys.toArray(new String[0])));
      FaTables.TypeKey t = d.types.get(order.typeKey);
      typeKeyBox.setSelectedItem(order.typeKey + (t == null ? "" : "  " + t.describe()));
      dateField.setText(order.timeCriteria);
      src.setText("<html><b>" + Text.html(label) + "</b>  main series " + Text.html(order.series.isEmpty() ? "?" : order.series) + "</html>");
      typeKeyInfo.setText(t == null ? " " : describe(t));
      for (JButton b : new JButton[] { bCafd, bSave, bRevert }) b.setEnabled(true);
      bApply.setEnabled(false);
      psdzHtml = "";
    } finally {
      loading = false;
    }
    recheck();
    // the I-steps PsdZ offers for this FA (in the background: the first PsdZ call can take a moment)
    iStepBox.setModel(new DefaultComboBoxModel<>(new String[] { "(working...)" }));
    Ui.background("I-steps", () -> {
      List<String> steps = Collections.emptyList();
      try { steps = possibleISteps(newId); } catch (Throwable x) { Log.log("FA Helper: I-steps: " + Log.why(x)); }
      String[] s = steps.isEmpty() ? new String[] { "(none from PsdZ)" } : steps.toArray(new String[0]);
      Ui.later(() -> { if (id == newId) iStepBox.setModel(new DefaultComboBoxModel<>(s)); });
    });
  }

  private void readFromEsys() throws Exception {
    List<Open> open = open(esys);
    open.removeIf(o -> o.logic.getModel() == null);
    if (open.isEmpty()) { status.setText("E-Sys has no FA open: read or load one in Coding > Vehicle order (or the FA editor) first."); return; }
    Open o = open.get(0);
    if (open.size() > 1) {                               // FAs open in more than one module: ask which
      String[] names = new String[open.size()];
      for (int i = 0; i < names.length; i++) {
        String tk = read(open.get(i).active()).typeKey;
        names[i] = (i + 1) + ". " + open.get(i).place() + " (" + (tk.isEmpty() ? "?" : tk) + ")";
      }
      Object pick = JOptionPane.showInputDialog(root, "E-Sys has an FA open in more than one place. Which one?", "FA Helper", JOptionPane.QUESTION_MESSAGE, null, names, names[0]);
      if (pick == null) return;
      o = open.get(Arrays.asList(names).indexOf(pick));
    }
    TFaList.Id active = o.active();
    if (active == null) { status.setText("E-Sys's FA list has no FA to use."); return; }
    // work on a copy; its FA at the same position as E-Sys's active one
    TFaList copy = FA_LIST.copy(o.model());
    show(copy, copy.getId().get(clamp(o.model().getId().indexOf(active), copy.getId().size())), o, "E-Sys FA (" + o.place() + ")");
    status.setText("Read E-Sys's FA (" + (order.typeKey.isEmpty() ? "?" : order.typeKey) + ", " + order.sa.size() + " options). Edits stay here until you Apply.");
    Log.log("FA Helper: read E-Sys's FA " + order.series + " " + order.typeKey);
  }

  private static int clamp(int i, int size) { return Math.max(0, Math.min(i, size - 1)); }

  private void openFile() {
    JFileChooser fc = new JFileChooser(faDir);
    fc.setFileFilter(new FileNameExtensionFilter("FA files (*.xml)", "xml"));
    if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
    try {
      File f = fc.getSelectedFile();
      TFaList l = FA_LIST.read(new StreamSource(f));
      if (l.getId().isEmpty()) { status.setText("That file has no FA."); return; }
      List<Open> open = open(esys);
      show(l, l.getId().get(0), open.isEmpty() ? null : open.get(0), f.getName());            // Apply can still hand it to E-Sys's FA editor
      status.setText("Opened " + f.getName() + ".");
    } catch (Throwable x) {
      status.setText("Could not open the FA: " + Log.why(x));
    }
  }

  private void apply() {
    if (order == null || source == null) return;
    if (!Props.applyAllowed()) {
      status.setText("Apply is off on E-Sys " + Props.versionText() + ": OpenLauncher wasn't tested with this version. Use Save FA as..., or tick \"Try anyway\" in "
          + "OpenLauncher and restart E-Sys.");
      return;
    }
    current();
    try {
      applyTo(source, list, order);
      list = FA_LIST.copy(source.model());
      id = list.getId().get(clamp(source.model().getId().indexOf(source.active()), list.getId().size()));
      base = read(id);
      bApply.setEnabled(false);
      status.setText("Applied to E-Sys's FA. Save it or write it in E-Sys as usual.");
      Log.log("FA Helper: applied FA " + order.typeKey + " (" + order.sa.size() + " options) to E-Sys's " + source.place());
    } catch (Throwable x) {
      status.setText("Apply failed: " + Log.why(x) + ". Use Save FA as... and load the file in E-Sys instead.");
      Log.log("FA Helper apply failed: " + Log.why(x));
    }
  }

  /** E-Sys's FA editor gets a copy of its document with this FA edited, shown the way E-Sys shows a changed document ("updated, not saved"). */
  static void applyTo(Open o, TFaList fallback, FaTables.Order order) throws Exception {
    TFaList model = o.model(), copy = FA_LIST.copy(model != null ? model : fallback);
    TFaList.Id target = copy.getId().get(model == null ? 0 : clamp(model.getId().indexOf(o.active()), copy.getId().size()));
    write(target, order);
    o.logic.setModel(copy);
    try { o.logic.activate(target); } catch (RuntimeException x) { /* a list with one FA has nothing to choose */ }
    if (o.files != null) o.files.openUpdated();
    else Log.log("FA Helper apply: no editor view found for the FA; E-Sys has the new FA but may show the old one until reopened");
  }

  private void save() {
    if (order == null) return;
    current();
    JFileChooser fc = new JFileChooser(faDir);
    fc.setSelectedFile(new File(faDir != null ? faDir : new File("."), "FA_" + order.series + "_" + order.typeKey + "_edited.xml"));
    fc.setFileFilter(new FileNameExtensionFilter("FA files (*.xml)", "xml"));
    if (fc.showSaveDialog(root) != JFileChooser.APPROVE_OPTION) return;
    File out = fc.getSelectedFile();
    if (!out.getName().toLowerCase(Locale.ROOT).endsWith(".xml")) out = new File(out.getPath() + ".xml");
    try {
      TFaList l = FA_LIST.copy(list);
      write(l.getId().get(clamp(list.getId().indexOf(id), l.getId().size())), order);
      try (OutputStream o = Files.newOutputStream(out.toPath())) { FA_LIST.write(l, o, true); }
      status.setText("Saved to " + out + ". Load it in E-Sys's FA editor or Coding.");
    } catch (Throwable x) {
      status.setText("Could not save: " + Log.why(x));
    }
  }

  /** Check CAFDs: the target SVT for the edited FA; its CAFDs that aren't in PSdZData; which added option brought each one in */
  private void checkCafds() {
    if (order == null || id == null) return;
    current();
    String iStep = String.valueOf(iStepBox.getSelectedItem());
    if (!iStep.matches("[A-Z0-9]{4}-\\d\\d-\\d\\d-\\d{3}")) { status.setText("No I-step from PsdZ for this FA."); return; }
    bCafd.setEnabled(false);
    status.setText("Calculating the target SVT with PsdZ (" + iStep + ")...");
    FaTables.Order o = order.copy(), was = base;
    TFaList l = list;
    int at = l.getId().indexOf(id);
    Ui.background("Check CAFDs", () -> {
      StringBuilder html = new StringBuilder();
      String note;
      try {
        note = cafdReport(l, at, o, was, iStep, html);
      } catch (Throwable x) {
        String msg = Log.why(x), shortMsg = msg.replaceAll("(?s)^.*Exception: ", "");
        html.setLength(0);
        html.append(item("#b42318", "✗ PsdZ couldn't calculate a target SVT: " + Text.html(shortMsg.substring(0, Math.min(300, shortMsg.length())))));
        if (msg.contains("C019")) html.append(item("#555560", "• C019 usually means your psdzdata doesn't know this type key at this I-step."));
        note = "PsdZ check failed.";
      }
      String n = note;
      Ui.later(() -> {
        psdzHtml = html.toString();
        render();
        status.setText(n);
        bCafd.setEnabled(true);
      });
    });
  }

  private static TFaList.Id with(TFaList l, int at, FaTables.Order o) throws Exception {
    TFaList c = FA_LIST.copy(l);
    TFaList.Id x = c.getId().get(clamp(at, c.getId().size()));
    write(x, o);
    return x;
  }

  private String cafdReport(TFaList l, int at, FaTables.Order o, FaTables.Order was, String iStep, StringBuilder html) throws Exception {
    Map<String, Cafd> target = targetCafds(with(l, at, o), iStep);
    Map<String, List<String>> have = cafds();
    Map<String, String> missing = new LinkedHashMap<>();
    for (Map.Entry<String, Cafd> e : target.entrySet()) {
      Cafd c = e.getValue();
      List<String> v = have.get(c.id);
      if (v == null) missing.put(e.getKey(), "CAFD " + c.id.toUpperCase(Locale.ROOT) + " isn't in your psdzdata");
      else if (!v.contains(c.version)) missing.put(e.getKey(), "CAFD " + c.id.toUpperCase(Locale.ROOT) + " version " + c.version + " isn't in your psdzdata (it has " + String.join(", ", v) + ")");
    }
    // which of the options added compared with the FA as read needs it (up to 15, one PsdZ call each)
    Map<String, List<String>> cause = new HashMap<>();
    int tried = 0;
    for (String c : o.sa) {
      if (was.sa.contains(c) || tried++ >= 15) continue;
      FaTables.Order without = o.copy();
      without.sa.remove(c);
      try {
        Map<String, Cafd> t2 = targetCafds(with(l, at, without), iStep);
        for (String k : target.keySet()) if (!t2.containsKey(k)) cause.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
      } catch (Exception x) {
        // PsdZ has no target without it: nothing to say about this option
      }
    }
    Set<String> ecus = new LinkedHashSet<>();
    for (Cafd c : target.values()) ecus.add(c.ecu);
    html.append(item("#2a5da8", "• PsdZ target SVT at " + Text.html(iStep) + ": " + target.size() + " CAFDs in " + ecus.size() + " ECUs."));
    for (Map.Entry<String, String> m : missing.entrySet())
      html.append(item("#b42318", "✗ " + Text.html(target.get(m.getKey()).ecu) + ": " + Text.html(m.getValue())
          + (cause.containsKey(m.getKey()) ? " (needed because of " + Text.html(String.join(", ", cause.get(m.getKey()))) + ")" : "") + "."));
    html.append(missing.isEmpty() ? item("#0b7a3e", "✓ Every CAFD this FA needs is in your psdzdata.")
        : item("#555560", "• Usually an ECU your psdzdata doesn't carry for this I-step (e.g. coded with NCD 2.0 / newer data)."));
    Log.log("FA Helper: target SVT " + o.typeKey + " @ " + iStep + ": " + target.size() + " CAFDs, " + missing.size() + " not in psdzdata");
    return missing.size() + " CAFD(s) missing from psdzdata.";
  }

  JComponent build() {
    root = new JPanel(new BorderLayout(0, 6));
    root.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
    JPanel top = new JPanel(new GridBagLayout());
    top.setBorder(BorderFactory.createTitledBorder(Props.tr("FA / VO Helper (Open CAFD Map)", "FA / VO 助手（Open CAFD Map）")));
    JButton bRead = new JButton(Props.tr("Read from E-Sys", "从 E-Sys 读取")), bOpen = new JButton(Props.tr("Open FA file...", "打开 FA 文件..."));
    typeKeyBox = new JComboBox<>();
    typeKeyBox.setEditable(true);
    typeKeyBox.setPrototypeDisplayValue("8888  G20 · 330i xDrive · SEDAN · USA · AWD · B46 ·····");
    dateField = new JTextField(5);
    dateField.setToolTipText("Build date as in the FA: MMYY, e.g. 0722 = July 2022");
    iStepBox = new JComboBox<>();
    iStepBox.setPrototypeDisplayValue("S18A-26-07-560 ····");
    only = new JCheckBox(Props.tr("Only this type key's options", "仅此型号代码的配置"), true);
    top.add(src, Ui.cell(0, 0, 1, 4));
    top.add(bRead, Ui.cell(4, 0, 0, 1));
    top.add(bOpen, Ui.cell(5, 0, 0, 1));
    top.add(new JLabel(Props.tr("Type key", "型号代码")), Ui.cell(0, 1, 0, 1));
    top.add(typeKeyBox, Ui.cell(1, 1, 0.5, 1));
    top.add(new JLabel(Props.tr("Build date (MMYY)", "生产日期（月年）")), Ui.cell(2, 1, 0, 1));
    top.add(dateField, Ui.cell(3, 1, 0, 1));
    top.add(new JLabel(Props.tr("I-step", "I 级")), Ui.cell(4, 1, 0, 1));
    top.add(iStepBox, Ui.cell(5, 1, 0, 1));
    top.add(typeKeyInfo, Ui.cell(0, 2, 1, 4));
    GridBagConstraints oc = Ui.cell(4, 2, 0, 2);
    top.add(only, oc);
    root.add(top, BorderLayout.NORTH);

    sa = new Column("sa", "Options (SALAPA)");
    ho = new Column("ho", "HO-words");
    e = new Column("e", "E-words");
    JPanel lists = new JPanel(new GridLayout(1, 3, 6, 0));
    lists.add(sa.panel);
    lists.add(ho.panel);
    lists.add(e.panel);
    findings = new JEditorPane("text/html", "");
    findings.setEditable(false);
    JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, lists, new JScrollPane(findings));
    split.setResizeWeight(0.72);
    root.add(split, BorderLayout.CENTER);

    JPanel bottom = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    bCafd.setToolTipText("Calculate the target SVT for this FA with E-Sys's PsdZ and list CAFDs your psdzdata doesn't have");
    bApply.setToolTipText("Hand the edited FA to E-Sys's FA editor (E-Sys marks it changed; save or write it in E-Sys as usual)");
    for (JButton b : new JButton[] { bCafd, bApply, bSave, bRevert }) { bottom.add(b); b.setEnabled(false); }
    bottom.add(status);
    root.add(bottom, BorderLayout.SOUTH);

    timer = new Timer(250, x -> recheck());
    timer.setRepeats(false);
    typeKeyBox.addActionListener(x -> {
      if (loading || order == null) return;
      current();
      FaTables.TypeKey t = tables.types.get(order.typeKey);
      typeKeyInfo.setText(t == null ? "Type key not in the tables" : describe(t));
      changed();
    });
    dateField.getDocument().addDocumentListener(Ui.onEdit(() -> { if (!loading && order != null) { current(); changed(); } }));
    only.addActionListener(x -> fill());
    bRead.addActionListener(x -> {
      try {
        readFromEsys();
      } catch (Throwable err) {
        status.setText("Could not read E-Sys's FA: " + Log.why(err));
        Log.log("FA Helper read: " + Log.why(err));
      }
    });
    bOpen.addActionListener(x -> openFile());
    bRevert.addActionListener(x -> {
      if (base == null) return;
      order = base.copy();
      FaTables.TypeKey t = tables.types.get(order.typeKey);
      loading = true;
      dateField.setText(order.timeCriteria);
      typeKeyBox.setSelectedItem(order.typeKey + (t == null ? "" : "  " + t.describe()));
      loading = false;
      psdzHtml = "";
      bApply.setEnabled(false);
      recheck();
      status.setText("Back to the FA as read.");
    });
    bCafd.addActionListener(x -> checkCafds());
    bApply.addActionListener(x -> apply());
    bSave.addActionListener(x -> save());
    try { tables(); } catch (Exception x) { noTables(x); }
    render();
    return root;
  }
}
