package openlauncher.agent;

import com.bmw.esys.domain.ConnectionProperties;
import com.bmw.esys.domain.control.ConnectionLogic;
import com.bmw.esys.domain.jaxb.svt.TDiagnosticAddress;
import com.bmw.esys.domain.jaxb.svt.TECU;
import com.bmw.esys.domain.jaxb.svt.TSVT;
import com.bmw.esys.domain.psdz.PsdzConnectionFactory;
import com.bmw.esys.domain.svt.SvtLogic;
import com.bmw.psdz.api.VehicleId;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * DTC: read the car's fault memory and clear it after coding, the way BimmerCode does. Talks to the car's gateway directly ({@link Hsfz}):
 * <ul>
 * <li>modules: one functional request (22 F186 to 0xDF, as E-Sys sends it) and every module that answers;
 * <li>read: 19 02 0C (report DTCs by status mask: pending + confirmed) per module;
 * <li>clear: one functional 14 FF FF FF (clear all) to 0xDF, as BimmerCode sends after coding; a module that doesn't answer that gets it directly.
 * Optional: BMW's info memory (31 01 0F 06) per module.
 * </ul>
 * Fault texts come from Open CAFD Map's shipped table (data\dtc\, built from ISTA by ocm/dtc_tables.py), by diagnostic address and fault code. Nothing
 * here touches coding data, the FA or the SVT.
 */
final class Dtc {
  private static final Color RED = new Color(0xB4, 0x23, 0x18), ORANGE = new Color(0xB5, 0x5A, 0x00), GREEN = new Color(0x0B, 0x7A, 0x3E), GREY = new Color(0x80, 0x80, 0x88);

  private final Esys esys;
  private final File data;

  Dtc(Esys esys, File data) {
    this.esys = esys;
    this.data = new File(data, "dtc");
  }

  // ---------------------------------------------------------------- fault texts

  /** "29\t480692" -> "en|de\ten|de..." */
  private Map<String, String> texts;
  private Map<Integer, String> modules;

  private static BufferedReader open(File f) throws IOException {
    BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(new FileInputStream(f), 65536), StandardCharsets.UTF_8), 65536);
    r.readLine();                                       // the header
    return r;
  }

  synchronized void loadTexts() {
    if (texts != null) return;
    Map<String, String> t = new HashMap<>();
    Map<Integer, String> m = new HashMap<>();
    String line;
    try (BufferedReader r = open(new File(data, "faults.tsv.gz"))) {
      while ((line = r.readLine()) != null) {
        int a = line.indexOf('\t');
        if (a >= 0 && line.length() > a + 7) t.put(line.substring(0, a + 7), line.substring(a + 8));
      }
    } catch (IOException e) {
      Log.log("DTC: no fault texts: " + e);
    }
    // module titles by diagnostic address, for modules E-Sys's SVT doesn't name
    try (BufferedReader r = open(new File(data, "modules.tsv.gz"))) {
      while ((line = r.readLine()) != null) {
        String[] s = line.split("\t", -1);
        if (s.length > 1) m.put(Integer.parseInt(s[0], 16), s[1]);
      }
    } catch (IOException e) {
      Log.log("DTC: no module names: " + e);
    }
    modules = m;
    texts = t;
    Log.log("DTC: " + t.size() + " fault texts loaded");
  }

  /** "English|Deutsch" in E-Sys's language, or in the other one when that's all there is */
  private static String language(String both) {
    int b = both.indexOf('|');
    String en = b < 0 ? both : both.substring(0, b), de = b < 0 ? "" : both.substring(b + 1);
    if (Locale.getDefault().getLanguage().equals("de")) return de.isEmpty() ? en : de;
    return en.isEmpty() ? de : en;
  }

  String moduleTitle(int addr) {
    loadTexts();
    String v = modules.get(addr);
    return v == null ? "" : language(v);
  }

  static final class Fault {
    String code, state, text = "";
    /** other texts ISTA has for this code */
    List<String> others = Collections.emptyList();
  }

  static final class Module {
    int addr;
    String error;
    final List<Fault> faults = new ArrayList<>();
  }

  Fault fault(int addr, String code, int status) {
    loadTexts();
    Fault f = new Fault();
    f.code = code;
    // DTC status byte (ISO 14229): bit 0 test failed (present now), bit 2 pending, bit 3 confirmed (stored)
    f.state = (status & 1) != 0 ? "present" : (status & 8) != 0 ? "stored" : (status & 4) != 0 ? "pending" : "status " + Text.hex2(status);
    String v = texts.get(Text.hex2(addr) + "\t" + code);
    if (v != null) {
      List<String> all = new ArrayList<>();
      for (String p : v.split("\t")) all.add(language(p));
      f.text = all.get(0);
      f.others = all.subList(1, all.size());
    }
    return f;
  }

  // ---------------------------------------------------------------- the fault memory

  static List<Integer> discover(Hsfz s) throws IOException {
    return new ArrayList<>(s.ask(Hsfz.FUNCTIONAL, "22F186", 4000, 700).keySet());
  }

  Module read(Hsfz s, int addr) throws IOException {
    Module m = new Module();
    m.addr = addr;
    String r = s.askOne(addr, "19020C");
    if (r == null) m.error = "no answer";
    else if (r.startsWith("7F")) m.error = "refused (" + r + ")";
    else if (!r.startsWith("5902")) m.error = "unexpected answer " + r.substring(0, Math.min(16, r.length()));
    else for (int i = 6; i + 8 <= r.length(); i += 8) m.faults.add(fault(addr, r.substring(i, i + 6), Integer.parseInt(r.substring(i + 6, i + 8), 16)));
    return m;
  }

  static final class Cleared {
    int count;
    final List<String> refused = new ArrayList<>(), silent = new ArrayList<>();
  }

  /** Clears every module's fault memory: one functional request, then directly where no answer came. */
  static Cleared clear(Hsfz s, Collection<Integer> addrs, boolean infoMemory) throws IOException {
    Cleared c = new Cleared();
    Map<Integer, String> got = s.ask(Hsfz.FUNCTIONAL, "14FFFFFF", 6000, 800);
    for (int a : addrs) if (!got.containsKey(a)) got.put(a, s.askOne(a, "14FFFFFF"));
    if (infoMemory) for (int a : addrs) s.askOne(a, "31010F06");
    for (int a : addrs) {
      String r = got.get(a);
      if (r == null) c.silent.add(Text.hex2(a));
      else if (r.equals("54")) c.count++;
      else c.refused.add(Text.hex2(a) + " (" + r + ")");
    }
    return c;
  }

  // ---------------------------------------------------------------- E-Sys's connection and module names

  private static ConnectionLogic logic() {
    try { return ConnectionLogic.getInstance(); } catch (Throwable e) { return null; }
  }

  private static boolean connected(ConnectionLogic l) {
    try { return l != null && l.isConnected(); } catch (Throwable e) { return false; }
  }

  /**
   * Every address the car E-Sys is connected to may have: the same car can be found on more than one network adapter (a VPN or virtual adapter next to
   * the ENET one), so the caller tries them in turn. A gateway-URL connection keeps its address in ConnectionProperties.url. A VIN connection doesn't:
   * E-Sys picks the car from the vehicles PsdZ found (ConnectionLogic.connectionVin) by its id (gatewayVin / vehicleInfo, e.g. "WBA..._DIAGADR10"),
   * and that VehicleId knows the address.
   *
   * @param search may ask PsdZ to search the network when E-Sys has no list (slow: never on Swing's thread)
   */
  List<String> addresses(boolean search) {
    ConnectionLogic l = logic();
    if (l != null && !connected(l)) return Collections.emptyList();
    ConnectionProperties cp = l == null ? null : l.getLastConnection();
    if (cp == null && esys.currentConnection() instanceof ConnectionProperties) cp = (ConnectionProperties) esys.currentConnection();
    if (cp == null) return Collections.emptyList();
    if (!Text.blank(cp.getUrl())) return Collections.singletonList(cp.getUrl());
    List<String> want = new ArrayList<>();
    if (!Text.blank(cp.getGatewayVin())) want.add(cp.getGatewayVin());
    if (!Text.blank(cp.getVehicleInfo())) want.add(cp.getVehicleInfo());
    Object known = l == null ? null : Esys.get(l, ConnectionLogic.class, "connectionVin");
    List<String> found = known instanceof VehicleId[] ? urls((VehicleId[]) known, want) : Collections.emptyList();
    if (!found.isEmpty() || !search) return found;
    try {      // nothing remembered: ask PsdZ for the vehicles on the network, as E-Sys's Open Connection dialog does
      return urls(PsdzConnectionFactory.getInstance().requestAvailableVehicles(), want);
    } catch (Throwable e) {
      return Collections.emptyList();
    }
  }

  private static List<String> urls(VehicleId[] cars, List<String> want) {
    if (cars == null) return Collections.emptyList();
    List<VehicleId> hits = new ArrayList<>();
    for (VehicleId v : cars)
      for (String w : want) if (w.equals(v.getAsString()) || w.equals(v.getId()) || String.valueOf(v.getAsString()).startsWith(w)) { hits.add(v); break; }
    if (hits.isEmpty() && cars.length == 1) hits.add(cars[0]);
    LinkedHashSet<String> out = new LinkedHashSet<>();
    for (VehicleId v : hits) {
      if (!Text.blank(v.getURL())) out.add(v.getURL());
      else if (v.getInetAddress() != null) out.add("tcp://" + v.getInetAddress().getHostAddress() + ":6801");
    }
    return new ArrayList<>(out);
  }

  /** Coding, flashing and E-Sys's other long operations show a modal progress dialog. */
  static boolean esysBusy() {
    for (Window w : Window.getWindows()) if (w instanceof Dialog && ((Dialog) w).isModal() && w.isShowing()) return true;
    return false;
  }

  /**
   * A car's gateway takes one tester connection at a time, so while E-Sys is connected DTC borrows its connection: it closes it with E-Sys's own
   * ConnectionLogic, does its work, and reopens it with the same settings. Returns null when there was nothing to borrow.
   */
  private static ConnectionLogic borrow() throws Exception {
    ConnectionLogic l = logic();
    if (!connected(l)) return null;
    l.closeConnection();
    Log.log("DTC: E-Sys's connection closed for DTC");
    return l;
  }

  private static boolean giveBack(ConnectionLogic l) {
    try { l.reopenConnection(); } catch (Throwable e) { Log.log("DTC: reopening E-Sys's connection failed: " + Log.why(e)); }
    boolean ok = connected(l);
    Log.log("DTC: E-Sys's connection " + (ok ? "reopened" : "NOT reopened"));
    return ok;
  }

  static final class Car implements java.io.Closeable {
    Hsfz session;
    List<Integer> addrs;
    String url;

    @Override public void close() { session.close(); }
  }

  /** The first address where modules answer. Tries several rounds: the gateway can take a moment to let go of E-Sys's connection. */
  static Car connect(List<String> urls, int rounds) throws Exception {
    String last = "no gateway";
    for (int r = 0; r < rounds; r++) {
      if (r > 0) Thread.sleep(700);
      for (String u : urls) {
        Car c = new Car();
        try {
          c.session = new Hsfz(u);
          c.addrs = discover(c.session);
          c.url = u;
          if (!c.addrs.isEmpty()) return c;
          last = "no module answered at " + u;
        } catch (IOException e) {
          last = u + ": " + e;
        }
        if (c.session != null) c.close();
      }
    }
    throw new IOException(last);
  }

  /** diagnostic address -> base variant, from E-Sys's SVT Actual (Coding) when one is loaded */
  Map<Integer, String> svtNames() {
    Map<Integer, String> names = new HashMap<>();
    Class<?> compare = Esys.find("com.bmw.esys.gui.svt.SvtCompareController");
    if (compare == null) return names;
    esys.walkModules((o, module) -> {
      if (!compare.isInstance(o)) return true;
      Object l = Esys.get(o, compare, "logicSvtActual");
      Object svt = l instanceof SvtLogic ? ((SvtLogic) l).getModel() : null;
      if (svt instanceof TSVT && ((TSVT) svt).getStandardSVT() != null) {
        for (TECU e : ((TSVT) svt).getStandardSVT().getEcu()) {
          if (e.getDiagnosticAddresses() == null) continue;
          for (TDiagnosticAddress d : e.getDiagnosticAddresses().getDiagnosticAddress()) names.put(Text.number(d.getPhysicalOffset()), e.getBaseVariant());
        }
      }
      return false;
    });
    return names;
  }

  // ---------------------------------------------------------------- the view

  private static final String[] COLUMNS = { "Module", "Address", "Fault code", "Status", "Description" };

  private static final class Row {
    String[] cells;
    /** 0 fault, 1 no answer, 2 no faults: the order they're listed in */
    int kind;
    List<String> others = Collections.emptyList();
  }

  private List<Row> rows = Collections.emptyList();
  private final AbstractTableModel model = new AbstractTableModel() {
    @Override public int getRowCount() { return rows.size(); }

    @Override public int getColumnCount() { return COLUMNS.length; }

    @Override public String getColumnName(int c) { return COLUMNS[c]; }

    @Override public Object getValueAt(int r, int c) { return rows.get(r).cells[c]; }
  };
  private final JTextField gateway = new JTextField(22);
  private final JButton bFromEsys = new JButton(Props.tr("From E-Sys", "来自 E-Sys")), bRead = new JButton(Props.tr("Read faults", "读取故障码")),
      bClear = new JButton(Props.tr("Clear all faults...", "清除全部故障码..."));
  private final JCheckBox info = new JCheckBox(Props.tr("Also clear info memory", "同时清除信息存储器"));
  private final JLabel status = new JLabel(Props.tr("Connect E-Sys to the car, then Read faults.", "先用 E-Sys 连接车辆，再读取故障码。"));
  private boolean busy, filling;
  /** The address follows E-Sys's connection; one typed into the field is used as it is. */
  private boolean fromEsys;

  JComponent build() {
    JPanel root = new JPanel(new BorderLayout(0, 6));
    root.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
    JPanel top = new JPanel(new GridBagLayout());
    top.setBorder(BorderFactory.createTitledBorder(Props.tr("DTC", "故障码")));
    top.add(new JLabel(Props.tr("Gateway", "网关")), Ui.cell(0, 0, 0, 1));
    top.add(gateway, Ui.cell(1, 0, 0.4, 1));
    top.add(bFromEsys, Ui.cell(2, 0, 0, 1));
    top.add(bRead, Ui.cell(3, 0, 0, 1));
    top.add(bClear, Ui.cell(4, 0, 0, 1));
    top.add(info, Ui.cell(5, 0, 0, 1));
    top.add(status, Ui.cell(0, 1, 1, 6));
    root.add(top, BorderLayout.NORTH);

    // a plain JTable: E-Sys's look and feel has no UI for subclasses of Swing components, nothing would be painted
    JTable table = new JTable(model);
    table.addMouseMotionListener(new MouseMotionAdapter() {
      @Override public void mouseMoved(MouseEvent e) {
        int r = table.rowAtPoint(e.getPoint());
        List<String> o = r >= 0 && r < rows.size() ? rows.get(r).others : Collections.emptyList();
        StringBuilder sb = new StringBuilder("<html>Also:");
        for (String s : o) sb.append("<br>&bull; ").append(Text.html(s));
        table.setToolTipText(o.isEmpty() ? null : sb.append("</html>").toString());
      }
    });
    table.setRowHeight(table.getRowHeight() + 4);
    int[] widths = { 210, 55, 75, 65, 520 };
    for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    DefaultTableCellRenderer base = new DefaultTableCellRenderer();
    table.setDefaultRenderer(Object.class, (t, v, sel, foc, r, c) -> {
      Component comp = base.getTableCellRendererComponent(t, v, sel, foc, r, c);
      int kind = r < rows.size() ? rows.get(r).kind : 0;
      if (!sel) comp.setForeground(c == 3 ? ("present".equals(v) ? RED : "stored".equals(v) ? ORANGE : GREY) : kind == 2 ? GREEN : kind == 1 ? GREY : t.getForeground());
      return comp;
    });
    root.add(new JScrollPane(table), BorderLayout.CENTER);

    gateway.getDocument().addDocumentListener(Ui.onEdit(() -> { if (!filling) fromEsys = false; }));
    List<String> now = addresses(false);
    if (!now.isEmpty()) setGateway(now.get(0));
    bFromEsys.addActionListener(e -> {
      List<String> u = addresses(false);
      setGateway(u.isEmpty() ? "" : u.get(0));
      status.setText(u.isEmpty() ? "E-Sys isn't connected to a car." : "Gateway from E-Sys: " + u.get(0));
    });
    bRead.addActionListener(e -> work("Reading", c -> readInto(c, "")));
    bClear.addActionListener(e -> {
      boolean withInfo = info.isSelected();
      String q = withInfo ? Props.tr("Clear all faults and the info memory?", "清除全部故障码和信息存储器？") : Props.tr("Clear all faults?", "清除全部故障码？");
      if (JOptionPane.showConfirmDialog(root, q, Props.tr("Clear all faults", "清除全部故障码"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE)
          != JOptionPane.OK_OPTION) return;
      work("Clearing", c -> {
        Cleared r = clear(c.session, c.addrs, withInfo);
        Log.log("DTC: cleared " + r.count + " of " + c.addrs.size() + " modules at " + c.session.where + (r.refused.isEmpty() ? "" : ", refused: " + String.join(" ", r.refused))
            + (r.silent.isEmpty() ? "" : ", no answer: " + String.join(" ", r.silent)));
        String head = "Cleared " + r.count + " of " + c.addrs.size() + " modules" + (r.refused.isEmpty() ? "" : "; refused by " + String.join(", ", r.refused))
            + (r.silent.isEmpty() ? "" : "; no answer from " + String.join(", ", r.silent)) + ". Read again: ";
        Thread.sleep(1500);                              // let the modules re-run their checks before reading back
        readInto(c, head);
      });
    });
    Ui.background("DTC texts", this::loadTexts);
    return root;
  }

  private void setGateway(String u) {
    filling = true;
    try { gateway.setText(u); } finally { filling = false; }
    fromEsys = true;
  }

  private void busy(boolean b) {
    busy = b;
    for (JComponent c : Arrays.asList(bRead, bClear, bFromEsys, gateway, info)) c.setEnabled(!b);
  }

  private void say(String s) { Ui.later(() -> status.setText(s)); }

  private interface CarJob { void run(Car c) throws Exception; }

  private void work(String label, CarJob job) {
    if (busy) return;
    String typed = fromEsys ? "" : gateway.getText().trim();
    if (!typed.isEmpty() && Hsfz.address(typed) == null) { status.setText("Not a gateway address: " + typed); return; }
    if (esysBusy()) { status.setText("E-Sys is busy."); return; }
    busy(true);
    status.setText(label + "...");
    Ui.background("DTC", () -> {
      ConnectionLogic borrowed = null;
      try {
        List<String> urls = typed.isEmpty() ? addresses(true) : Collections.singletonList(typed);      // before borrowing: needs E-Sys connected
        if (urls.isEmpty()) { say("Connect E-Sys to the car first."); return; }
        borrowed = borrow();
        say("Finding the car's modules...");
        try (Car c = connect(urls, borrowed != null ? 5 : 1)) {
          if (typed.isEmpty()) Ui.later(() -> setGateway(c.url));
          job.run(c);
        }
      } catch (Throwable e) {
        Log.log("DTC: " + Log.why(e));
        say("No connection: " + (e instanceof IOException ? e.getMessage() : Log.why(e)));
      } finally {
        if (borrowed != null && !giveBack(borrowed))
          Ui.later(() -> status.setText(status.getText() + " E-Sys's connection couldn't be reopened: use Open Connection."));
        Ui.later(() -> busy(false));
      }
    });
  }

  private String name(Map<Integer, String> svt, int addr) {
    String n = svt.get(addr);
    return Text.blank(n) ? moduleTitle(addr) : n;
  }

  private void readInto(Car c, String before) throws IOException {
    Map<Integer, String> svt = svtNames();
    List<Row> l = new ArrayList<>();
    int total = 0, i = 0;
    for (int a : c.addrs) {
      String n = name(svt, a), hex = "0x" + Text.hex2(a);
      say("Reading " + (n.isEmpty() ? hex : n) + " (" + ++i + " of " + c.addrs.size() + ")");
      Module m = read(c.session, a);
      if (m.error != null || m.faults.isEmpty()) {
        Row r = new Row();
        r.kind = m.error != null ? 1 : 2;
        r.cells = new String[] { n, hex, "", "", m.error != null ? m.error : "No faults" };
        l.add(r);
      }
      for (Fault f : m.faults) {
        Row r = new Row();
        r.cells = new String[] { n, hex, f.code, f.state, f.text.isEmpty() ? "-" : f.text };
        r.others = f.others;
        l.add(r);
        total++;
      }
    }
    l.sort(Comparator.<Row>comparingInt(r -> r.kind).thenComparing(r -> r.cells[1]));
    String done = before + total + " fault" + (total == 1 ? "" : "s") + " in " + c.addrs.size() + " modules.";
    Ui.later(() -> {
      rows = l;
      model.fireTableDataChanged();
      status.setText(done);
    });
    Log.log("DTC: read " + c.addrs.size() + " modules at " + c.session.where + ", " + total + " faults");
  }
}
