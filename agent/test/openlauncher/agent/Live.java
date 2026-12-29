package openlauncher.agent;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.SwingUtilities;

/**
 * Maintainer check of the whole agent in a real E-Sys window. E-Sys is started exactly as OpenLauncher starts it, with {@code -Docm.main} set to this class,
 * which starts E-Sys itself and then works the tools through their own buttons. Nothing is saved and no car is needed: DTC talks to a pretend gateway, and
 * the FA/SVT backup goes to the folder given as {@code -Docm.datadir}. Settings: {@code -Dlive.out} (folder for results and pictures), {@code -Dlive.ncd},
 * {@code -Dlive.ncd2}, {@code -Dlive.fa}, {@code -Dlive.svt}.
 */
public final class Live {
  private Live() { }

  private static final File OUT = new File(System.getProperty("live.out"));
  private static final List<String> LINES = new ArrayList<>();
  private static int failed;

  private static synchronized void say(String s) {
    LINES.add(s);
    try { Files.write(new File(OUT, "live.txt").toPath(), LINES, StandardCharsets.UTF_8); } catch (Exception e) { /* nothing to do about it */ }
  }

  private static void check(boolean ok, String what) {
    if (!ok) failed++;
    say((ok ? "PASS " : "FAIL ") + what);
  }

  interface Get<T> { T get() throws Exception; }

  private static <T> T edt(Get<T> g) throws Exception {
    Object[] r = new Object[2];
    SwingUtilities.invokeAndWait(() -> { try { r[0] = g.get(); } catch (Throwable e) { r[1] = e; } });
    if (r[1] != null) throw new Exception((Throwable) r[1]);
    @SuppressWarnings("unchecked") T t = (T) r[0];
    return t;
  }

  private static <T> T await(String what, int seconds, Get<T> g) throws Exception {
    Exception last = null;
    for (long end = System.currentTimeMillis() + seconds * 1000L; System.currentTimeMillis() < end; Thread.sleep(50)) {
      try {
        T t = g.get();
        if (t != null && !Boolean.FALSE.equals(t)) return t;
      } catch (Exception e) {
        last = e;
      }
    }
    throw new Exception("timed out waiting for " + what + (last == null ? "" : " (" + last + ")"));
  }

  private static <C extends Component> List<C> all(Component root, Class<C> type, Predicate<C> which) {
    List<C> out = new ArrayList<>();
    collect(root, type, which, out);
    return out;
  }

  private static <C extends Component> void collect(Component c, Class<C> type, Predicate<C> which, List<C> out) {
    if (type.isInstance(c) && which.test(type.cast(c))) out.add(type.cast(c));
    if (c instanceof Container) for (Component k : ((Container) c).getComponents()) collect(k, type, which, out);
  }

  private static JFrame frame;
  private static Esys esys;

  private static AbstractButton button(String text) throws Exception {
    return await("the button " + text, 10, () -> edt(() -> {
      List<AbstractButton> l = all(frame, AbstractButton.class, b -> b.isShowing() && (text.equals(b.getText()) || text.equals(b.getName())));
      return l.isEmpty() ? null : l.get(0);
    }));
  }

  private static void click(String text) throws Exception {
    AbstractButton b = button(text);
    edt(() -> { b.doClick(0); return null; });
  }

  private static void tool(String id) throws Exception {
    click("OpenLauncher");
    click("openlauncher." + id);
    Thread.sleep(300);
  }

  private static JTable table(String column) throws Exception {
    return await("the table with " + column, 10, () -> edt(() -> {
      List<JTable> l = all(frame, JTable.class, t -> { for (int i = 0; i < t.getColumnCount(); i++) if (t.isShowing() && t.getColumnName(i).equals(column)) return true; return false; });
      return l.isEmpty() ? null : l.get(0);
    }));
  }

  private static String label(String containing) throws Exception {
    return edt(() -> {
      List<JLabel> l = all(frame, JLabel.class, x -> x.isShowing() && String.valueOf(x.getText()).contains(containing));
      return l.isEmpty() ? null : l.get(0).getText();
    });
  }

  private static void picture(String name) throws Exception {
    Thread.sleep(300);
    String d = dialogs();
    if (!d.isEmpty()) say("     E-Sys shows " + d);
    edt(() -> {
      BufferedImage im = new BufferedImage(frame.getWidth(), frame.getHeight(), BufferedImage.TYPE_INT_RGB);
      Graphics2D g = im.createGraphics();
      frame.paint(g);
      g.dispose();
      javax.imageio.ImageIO.write(im, "png", new File(OUT, name + ".png"));
      return null;
    });
  }

  private static void open(String module, String file) throws Exception {
    Map<String, Object> p = new HashMap<>();
    p.put("file", new File(file));
    Throwable[] failed = new Throwable[1];
    java.util.concurrent.CountDownLatch open = new java.util.concurrent.CountDownLatch(1);
    SwingUtilities.invokeLater(() -> { try { esys.openModule(module, "module.section.editors", p); } catch (Throwable e) { failed[0] = e; } finally { open.countDown(); } });
    // E-Sys may ask first whether to save what the last tool changed
    while (!open.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
      if (dialogs().isEmpty()) continue;
      say("     E-Sys asks " + dialogs());
      edt(() -> {
        for (Window w : Window.getWindows())
          if (w instanceof Dialog && w.isShowing() && ((Dialog) w).isModal()) for (AbstractButton b : all(w, AbstractButton.class, x -> "No".equals(x.getText()) || "Nein".equals(x.getText()))) { b.doClick(0); return null; }
        return null;
      });
    }
    if (failed[0] != null) throw new Exception(failed[0]);
  }

  private static JTree fdlTree() throws Exception { return edt(() -> CheatSheet.findTree(frame)); }

  private static boolean marked(String id) throws Exception {
    return edt(() -> all(frame, AbstractButton.class, b -> ("openlauncher." + id).equals(b.getName()) && b.getBorder() instanceof javax.swing.border.CompoundBorder).size() == 1);
  }

  // ---------------------------------------------------------------- the checks

  private static void cheatSheet() throws Exception {
    open("FDLEditor", System.getProperty("live.ncd"));
    JTree tree = await("the NCD", 30, Live::fdlTree);
    Caf caf = edt(() -> Caf.MODEL.caf(TreeWatch.document(tree)));
    int unnamed = edt(() -> {
      int n = 0;
      for (Caf.Group g : caf.groups()) if (!"SYSTEM".equals(g.kind())) for (Caf.Function f : g.functions()) if (".".equals(f.name())) n++;
      return n;
    });
    check(unnamed == 0, "names are there when the NCD is (" + unnamed + " functions without one)");

    tool("cheat");
    check(marked("cheat"), "Cheat Sheet is marked in the section");
    String info = await("the checked entries", 20, () -> label("cheat sheet entries"));
    say("     " + info.replaceAll("<[^>]+>", ""));
    check(fdlTree() == tree && edt(tree::isShowing), "the NCD stays open beside the cheat sheets");
    JTable entries = table("Description");
    // Apply an entry that fits, through the pane's own buttons
    int row = edt(() -> { for (int r = 0; r < entries.getRowCount(); r++) { say("     " + entries.getValueAt(r, 0) + "  " + entries.getValueAt(r, 1)); }
      for (int r = 0; r < entries.getRowCount(); r++) if (entries.getValueAt(r, 0).equals(CheatSheet.Status.OK.text) || entries.getValueAt(r, 0).equals(CheatSheet.Status.CUSTOM.text)) return r; return -1; });
    check(row >= 0, "an entry fits this CAFD version");
    if (row >= 0) {
      String name = edt(() -> { entries.setRowSelectionInterval(row, row); return String.valueOf(entries.getValueAt(row, 1)); });
      click("Go to");
      check(edt(() -> tree.getSelectionPath() != null), "Go to selects the function");
      picture("cheat");
      click("Apply");
      String said = label("value(s) set in the FDL editor");
      int now = edt(() -> { for (int r = 0; r < entries.getRowCount(); r++) if (entries.getValueAt(r, 1).equals(name) && entries.getValueAt(r, 0).equals(CheatSheet.Status.SET.text)) return r; return -1; });
      check(now >= 0 && said != null, "Apply '" + name + "': " + said);
    }
    // every kind of value on a function of the open NCD
    String values = edt(() -> {
      CheatSheet.Index ix = CheatSheet.index(tree);
      int picked = 0, typed = 0;
      for (CheatSheet.Hit h : ix.functions.values()) {
        if (h.function.values().size() < 2 || h.function.read() == null) continue;
        String cur = h.function.read().code();
        for (Caf.Value p : h.function.values()) {
          String hex = p.code();
          if (hex.isEmpty() || hex.equals(cur)) continue;
          CheatSheet.Check c = new CheatSheet.Check();
          c.hit = h; c.value = p; c.hex = c.customHex = hex; c.name = h.function.name();
          if (picked <= typed) { CheatSheet.apply(esys, tree, c); if (h.function.read().code().equals(hex)) picked++; else return "not taken: " + c.name; }
          else { CheatSheet.applyCustom(esys, tree, c); typed++; }
          break;
        }
        if (picked >= 10 && typed >= 10) return null;
      }
      return picked + " picked, " + typed + " typed only";
    });
    check(values == null, "10 values picked by name and 10 typed as hex" + (values == null ? "" : ": " + values));
    check(true, "the longest list can be opened: " + longestList(tree));
  }

  /** Edits the value with the longest labels of the open NCD: E-Sys has to show its whole drop-down list (issue 40). */
  private static String longestList(JTree tree) throws Exception {
    CheatSheet.Hit hit = edt(() -> {
      CheatSheet.Hit longest = null;
      int most = 0;
      for (CheatSheet.Hit h : CheatSheet.index(tree).functions.values()) {
        if (h.function.values().size() < 2 || h.function.read() == null) continue;
        for (Caf.Value v : h.function.values()) if (v.name() != null && v.name().length() > most) { most = v.name().length(); longest = h; }
      }
      return longest;
    });
    edt(() -> {
      for (int i = 0; i < hit.node.getChildCount(); i++) {
        com.bmw.esys.gui.component.DefaultValidatingTreeNode c = (com.bmw.esys.gui.component.DefaultValidatingTreeNode) hit.node.getChildAt(i);
        if (!Caf.MODEL.isRead(c.getUserObjectNoWrapper())) continue;
        javax.swing.tree.TreePath p = new javax.swing.tree.TreePath(((javax.swing.tree.DefaultMutableTreeNode) c.getChildAt(0)).getPath());
        tree.expandPath(p.getParentPath());
        tree.setSelectionPath(p);
        tree.scrollPathToVisible(p);
        tree.startEditingAtPath(p);
      }
      return null;
    });
    Thread.sleep(300);
    picture("list");
    return edt(() -> {
      List<javax.swing.JComboBox> l = all(tree, javax.swing.JComboBox.class, x -> true);
      if (l.isEmpty()) throw new IllegalStateException("no list for " + hit.function.name());
      java.awt.Rectangle list = l.get(0).getBounds();
      Component row = l.get(0).getParent();
      if (!new java.awt.Rectangle(row.getSize()).contains(list)) throw new IllegalStateException("the list of " + hit.function.name() + " is at " + list + ", outside its row of " + row.getSize());
      tree.cancelEditing();
      return hit.function.name() + ", " + list.width + " px";
    });
  }

  private static void compare() throws Exception {
    tool("compare");
    check(marked("compare") && !marked("cheat"), "Compare NCD is marked, Cheat Sheet isn't");
    edt(() -> {
      List<JTextField> f = all(frame, JTextField.class, x -> x.isShowing() && x.getParent() instanceof javax.swing.JPanel && x.getColumns() == 0 && x.isEditable());
      f.get(0).setText(System.getProperty("live.ncd"));
      f.get(1).setText(System.getProperty("live.ncd2"));
      return null;
    });
    click("Compare");
    String said = await("the comparison", 60, () -> label(" differ."));
    check(said != null && said.contains("functions") && table("Hex").getRowCount() > 0, "Compare NCD: " + said);
    picture("compare");
  }

  private static void fa(File home) throws Exception {
    open("FAFPEditor", System.getProperty("live.fa"));
    FaHelper.Open doc = await("the FA", 40, () -> edt(() -> { List<FaHelper.Open> l = FaHelper.open(esys); return l.isEmpty() || l.get(0).logic.getModel() == null ? null : l.get(0); }));
    check(!marked("compare"), "the section's mark goes when E-Sys shows a module of its own");
    FaTables.Order before = edt(() -> doc.active().read());
    say("     FA " + before.series + " " + before.typeKey + ", " + before.sa.size() + " options, in " + doc.place());
    tool("fahelper");
    click("Read from E-Sys");
    await("the options", 10, () -> label("options). Edits stay here"));
    JTable options = table("Code");
    check(edt(options::getRowCount) >= before.sa.size(), "the option list has " + edt(options::getRowCount) + " rows");
    // E-Sys refuses an FA with an option BMW's FA-to-FP mapping doesn't have: tick one it has
    List<String> known = new FaTables(new File(new File(Props.dir("root"), "data"), "fa")).known(before.series, "SA");
    String ticked = edt(() -> { for (int r = 0; r < options.getRowCount(); r++) { String c = String.valueOf(options.getValueAt(r, 1)); if (!before.sa.contains(c) && known.contains(c)) { options.setValueAt(true, r, 0); return c; } } return null; });
    Thread.sleep(500);                                   // the check runs a moment after the edit
    picture("fahelper");
    click("Apply to E-Sys FA");
    FaTables.Order after = edt(() -> doc.active().read());
    java.util.TreeSet<String> gained = new java.util.TreeSet<>(after.sa);
    gained.removeAll(before.sa);
    check(gained.equals(java.util.Collections.singleton(ticked)) && after.sa.containsAll(before.sa) && after.ho.equals(before.ho) && after.e.equals(before.e)
        && after.typeKey.equals(before.typeKey) && after.timeCriteria.equals(before.timeCriteria), "Apply: E-Sys's FA gained " + gained + " and nothing else changed");
    // PsdZ: I-steps and the target SVT
    await("PsdZ's I-steps", 60, () -> edt(() -> all(frame, javax.swing.JComboBox.class, b -> b.isShowing() && String.valueOf(b.getSelectedItem()).matches("[A-Z0-9]{4}-\\d\\d-\\d\\d-\\d{3}")).size() > 0));
    click("Check CAFDs (PsdZ)");
    // E-Sys 3.35 can't calculate with a current PSdZData (nor can its own Coding view): then the FA Helper has to say so
    String cafds = await("the target SVT", 180, () -> { String l = label("missing from psdzdata."); return l != null ? l : label(FaHelper.DATA_TOO_NEW); });
    check(cafds != null && (esys instanceof Esys.V3 || !cafds.contains(FaHelper.DATA_TOO_NEW)), "Check CAFDs: " + cafds);
    picture("facafds");

    // the backup: an FA from a file or changed by us isn't one; one E-Sys says it read from the car is
    File bak = new File(new File(home, "FA"), "FABak");
    Thread.sleep(1500);
    check(!bak.exists(), "no backup of an FA from a file or changed by the FA Helper");
    Orders copy = doc.model().copy();
    readFromCar(doc, copy);
    String[] saved = await("the backup", 15, () -> { String[] l = bak.list((d, n) -> n.endsWith(".xml")); return l != null && l.length > 0 ? l : null; });
    check(saved.length == 1 && saved[0].matches("[A-Z]\\w{3}_.{7}\\.xml"), "an FA read from the vehicle is saved as " + saved[0].replaceAll("_.{7}", "_*******"));
    check(Orders.KIND.read(new javax.xml.transform.stream.StreamSource(new File(bak, saved[0]))).orders().get(0).read().sa.equals(after.sa), "the backup has the same options");
    readFromCar(doc, copy.copy());
    Thread.sleep(2500);
    check(bak.list().length == 1, "reading the same FA again makes no second copy");
  }

  /** an SVT read from the car: it has no VIN of its own, so the name comes from the FA that's open */
  private static void svt(File home) throws Exception {
    open("SVTEditor", System.getProperty("live.svt"));
    Object[] doc = await("the SVT", 40, () -> edt(() -> {
      Object[] d = new Object[2];
      esys.walkModules((o, module) -> {
        if (d[0] == null && module.equals("SVTEditor") && o instanceof com.bmw.esys.gui.AbstractTreeController
            && Esys.logic(o) instanceof com.bmw.esys.domain.svt.SvtLogic
            && Esys.logic(o).getModel() != null) {
          d[0] = Esys.logic(o);
          d[1] = Esys.get(o, com.bmw.esys.gui.AbstractTreeController.class, "fileHandling");
        }
        return true;
      });
      return d[0] == null ? null : d;
    }));
    File bak = new File(new File(home, "SVT"), "SVTBak");
    Thread.sleep(1500);
    check(!bak.exists(), "no backup of an SVT from a file");
    softwareNames(doc[1]);
    com.bmw.esys.domain.svt.SvtLogic logic = (com.bmw.esys.domain.svt.SvtLogic) doc[0];
    // a new document, as after a read (E-Sys reports nothing when it's given the one it has)
    com.bmw.esys.domain.jaxb.svt.TSVT model = Jaxb.typed(com.bmw.esys.domain.jaxb.svt.TSVT.class, new javax.xml.namespace.QName("http://bmw.com/2005/psdz.data.svt", "svt"))
        .copy((com.bmw.esys.domain.jaxb.svt.TSVT) logic.getModel());
    edt(() -> { logic.setModel(model); doc[1].getClass().getMethod("openRead").invoke(doc[1]); return null; });
    String[] saved = await("the backup", 15, () -> { String[] l = bak.list((d, n) -> n.endsWith(".xml")); return l != null && l.length > 0 ? l : null; });
    byte[] xml = Files.readAllBytes(new File(bak, saved[0]).toPath());
    check(saved.length == 1 && saved[0].matches("[A-Z]\\w{3}_.{7}\\.xml"), "an SVT read from the vehicle is saved as " + saved[0].replaceAll("_.{7}", "_*******"));
    check(Backup.same(xml, Files.readAllBytes(new File(System.getProperty("live.svt")).toPath())), "the backup is the same SVT (" + xml.length / 1024 + " KB)");
  }

  /** BMW's names on the rows of the open SVT, and none of them in the file E-Sys saves */
  private static void softwareNames(Object fileHandling) throws Exception {
    JTree tree = await("the SVT's tree", 10, () -> edt(() -> {
      List<JTree> l = all(frame, JTree.class, t -> t.isShowing() && t.getRowCount() > 0);
      return l.isEmpty() ? null : l.get(0);
    }));
    int[] n = new int[2];
    String[] example = new String[1];
    long t0 = System.nanoTime();
    edt(() -> {
      for (int i = 0; i < tree.getRowCount() && i < 20000; i++) tree.expandRow(i);
      for (int i = 0; i < tree.getRowCount(); i++) {
        Object node = tree.getPathForRow(i).getLastPathComponent();
        String drawn = ((JLabel) tree.getCellRenderer().getTreeCellRendererComponent(tree, node, false, true, true, i, false)).getText();
        if (!drawn.matches("[A-Z]{4}_[0-9A-F]{8}_\\d{3}_\\d{3}_\\d{3}.*")) continue;
        n[0]++;
        if (drawn.endsWith("]")) { n[1]++; if (drawn.startsWith("SWF")) example[0] = drawn; }
      }
      return null;
    });
    check(n[0] > 20 && n[1] >= n[0] * 9 / 10, n[1] + " of " + n[0] + " parts have their name (" + tree.getRowCount() + " rows, " + (System.nanoTime() - t0) / 1000000 + " ms), like " + example[0]);
    picture("svt");
    File copy = new File(OUT, "saved.xml");
    java.lang.reflect.Method saveAs = fileHandling.getClass().getMethod("saveAs", File.class);
    saveAs.setAccessible(true);
    edt(() -> { saveAs.invoke(fileHandling, copy); return null; });
    byte[] xml = Files.readAllBytes(copy.toPath());
    check(Backup.same(xml, Files.readAllBytes(new File(System.getProperty("live.svt")).toPath())), "E-Sys saves the same SVT, without the names (" + xml.length / 1024 + " KB)");
  }

  /** puts an FA into E-Sys the way E-Sys does after reading it from a car */
  private static void readFromCar(FaHelper.Open doc, Orders fa) throws Exception {
    edt(() -> {
      doc.logic.setModel(fa.model());
      Orders.KIND.activate(doc.logic, fa.orders().get(0));
      doc.files.getClass().getMethod("openRead").invoke(doc.files);
      return null;
    });
  }

  /** the modal windows E-Sys has open, with their texts */
  private static String dialogs() throws Exception {
    return edt(() -> {
      StringBuilder sb = new StringBuilder();
      for (Window w : Window.getWindows()) if (w instanceof Dialog && w.isShowing() && ((Dialog) w).isModal()) {
        sb.append('[').append(((Dialog) w).getTitle()).append(' ').append(w.getClass().getName());
        for (JLabel l : all(w, JLabel.class, x -> !Text.blank(x.getText()))) sb.append(" / ").append(l.getText(), 0, Math.min(60, l.getText().length()));
        sb.append(']');
      }
      return sb.toString();
    });
  }

  private static void dtc() throws Exception {
    try (Tests.FakeCar car = new Tests.FakeCar()) {
      tool("dtc");
      edt(() -> { all(frame, JTextField.class, x -> x.isShowing() && x.getColumns() == 22).get(0).setText("127.0.0.1:" + car.server.getLocalPort()); return null; });
      click("Read faults");
      String said;
      try { said = await("the faults", 30, () -> label("faults in 3 modules.")); } catch (Exception e) { say("     requests: " + car.requests + ", dialogs " + dialogs() + ", says " + label("...") + label(".")); throw e; }
      JTable t = table("Fault code");
      check(edt(t::getRowCount) == 4, "DTC reads: " + said + " First row: " + edt(() -> t.getValueAt(0, 0) + " " + t.getValueAt(0, 2) + " " + t.getValueAt(0, 3) + " " + t.getValueAt(0, 4)));
      picture("dtc");
      AbstractButton clear = button("Clear all faults...");
      SwingUtilities.invokeLater(() -> clear.doClick(0));                                    // opens a question
      await("the question", 10, () -> edt(() -> {
        for (Window w : Window.getWindows()) if (w instanceof Dialog && w.isShowing()) for (AbstractButton b : all(w, AbstractButton.class, x -> "OK".equals(x.getText()))) { b.doClick(0); return true; }
        return null;
      }));
      said = await("the cleared faults", 40, () -> label("Read again: 0 faults"));
      check(said != null && car.cleared, "DTC clears after the question: " + said);
    }
  }

  /** The vehicle profile of another main series: its labels are made on demand with this E-Sys's own PsdZ. */
  private static void profile() throws Exception {
    File defs = Props.dir("defs");
    String series = "F020";
    List<Object> cats = new ArrayList<>();
    Profile fp = Caf.MODEL instanceof Caf3.Model3 ? profile3(series, cats) : profile25(series, cats);
    Names names = new Names(defs, Props.dir("contrib"), "G020", new OnDemand(Props.dir("exe"), Props.dir("runtime")));
    long t0 = System.nanoTime();
    names.label(fp);
    await("FP_" + series, 90, () -> names.profileFile(series) != null);
    long ms = (System.nanoTime() - t0) / 1_000_000;
    Thread.sleep(300);
    check(names.label(fp), "the profile of " + series + " gets its labels, made in " + ms + " ms");
    int n = 0;
    for (Object c : cats) if (c.getClass().getMethod("getName").invoke(c) != null) n++;
    check(n > 10, n + " categories have names");
  }

  /** a profile of that series with categories 1 to 199, without names */
  private static Profile profile25(String series, List<Object> cats) throws Exception {
    com.bmw.esys.domain.jaxb.fp.TFzgProfil fp = new com.bmw.esys.domain.jaxb.fp.TFzgProfil();
    com.bmw.esys.domain.jaxb.fp.TFzgProfil.Header h = new com.bmw.esys.domain.jaxb.fp.TFzgProfil.Header();
    com.bmw.esys.domain.jaxb.fp.TFzgProfil.StandardFP s = new com.bmw.esys.domain.jaxb.fp.TFzgProfil.StandardFP();
    set(h, "setMainSeries", String.class, series);
    set(fp, "setHeader", com.bmw.esys.domain.jaxb.fp.TFzgProfil.Header.class, h);
    set(fp, "setStandardFP", com.bmw.esys.domain.jaxb.fp.TFzgProfil.StandardFP.class, s);
    for (int v = 1; v < 200; v++) {
      com.bmw.esys.domain.jaxb.fp.TCategory c = new com.bmw.esys.domain.jaxb.fp.TCategory();
      set(c, "setVal", short.class, (short) v);
      s.getCat().add(c);
      cats.add(c);
    }
    return Profile.of(fp);
  }

  /** the same with E-Sys 3.x's classes */
  @SuppressWarnings("unchecked")
  private static Profile profile3(String series, List<Object> cats) {
    com.bmw.esys.domain.base.fp.TFzgProfil.HeaderType h = Tests.bean(com.bmw.esys.domain.base.fp.TFzgProfil.HeaderType.class);
    h.setMainSeries(series);
    com.bmw.esys.domain.base.fp.TFzgProfil.StandardFPType s = Tests.bean(com.bmw.esys.domain.base.fp.TFzgProfil.StandardFPType.class);
    for (int v = 1; v < 200; v++) {
      com.bmw.esys.domain.base.fp.TCategory c = Tests.bean(com.bmw.esys.domain.base.fp.TCategory.class);
      c.setVal((short) v);
      s.getCat().add(c);
      cats.add(c);
    }
    return Profile.of(Tests.bean(com.bmw.esys.domain.base.fp.TFzgProfil.class, "Header", h, "StandardFP", s));
  }

  private static void set(Object o, String method, Class<?> type, Object v) throws Exception { o.getClass().getMethod(method, type).invoke(o, v); }

  private static void run() throws Exception {
    esys = await("E-Sys", 60, Esys::get);
    frame = await("E-Sys's window", 120, () -> { JFrame f = esys.frame(); return f != null && f.isShowing() ? f : null; });
    say("E-Sys " + Props.ESYS_VERSION + ", Java " + System.getProperty("java.version") + ", " + esys.getClass().getSimpleName());
    button("OpenLauncher");
    Thread.sleep(1500);
    // E-Sys's own notes at the start (a new version, WAVE-11, VIN protection, what's new), one after the other: closed like a user would
    for (int quiet = 0; quiet < 8; quiet++, Thread.sleep(250)) {
      if (dialogs().isEmpty()) continue;
      quiet = 0;
      edt(() -> {
        for (Window w : Window.getWindows()) {
          if (!(w instanceof Dialog) || !w.isShowing() || !((Dialog) w).isModal()) continue;
          List<AbstractButton> ok = all(w, AbstractButton.class, x -> "OK".equals(x.getText()) || "Close".equals(x.getText()));
          if (ok.isEmpty()) w.dispatchEvent(new java.awt.event.WindowEvent(w, java.awt.event.WindowEvent.WINDOW_CLOSING)); else ok.get(0).doClick(0);
        }
        return null;
      });
    }
    File home = Props.dir("datadir");
    for (Object[] part : new Object[][] { { "Cheat Sheet", (Part) Live::cheatSheet }, { "Compare NCD", (Part) Live::compare }, { "FA Helper", (Part) () -> fa(home) },
        { "SVT backup", (Part) () -> svt(home) }, { "DTC", (Part) Live::dtc }, { "Vehicle profile", (Part) Live::profile } }) {
      say("-- " + part[0]);
      try { ((Part) part[1]).run(); } catch (Throwable e) { failed++; say("FAIL " + part[0] + ": " + Log.why(e) + (e.getCause() == null ? "" : " / " + e.getCause())); e.printStackTrace(); picture("failed-" + part[0]); }
    }
  }

  interface Part { void run() throws Exception; }

  public static void main(String[] args) throws Exception {
    OUT.mkdirs();
    Thread t = new Thread(() -> {
      try { run(); } catch (Throwable e) { failed++; say("FAIL " + e); }
      say("DONE " + (failed == 0 ? "PASS" : failed + " FAILED"));
      Log.flush();
      Runtime.getRuntime().halt(failed == 0 ? 0 : 1);     // no question about saving: nothing was written
    }, "live-test");
    t.setDaemon(true);
    t.start();
    Class.forName(System.getProperty("live.main")).getMethod("main", String[].class).invoke(null, (Object) args);
  }
}
