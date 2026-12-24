package openlauncher.agent;

import com.bmw.esys.domain.ConnectionProperties;
import com.bmw.esys.domain.AbstractLogicJaxb2;
import com.bmw.esys.domain.fa.FalLogic;
import com.bmw.esys.domain.jaxb.fal.TFaList;
import com.bmw.esys.domain.svt.SvtLogic;
import com.bmw.esys.gui.AbstractTreeController;
import com.bmw.esys.gui.DefaultFileHandlingController;
import com.bmw.esys.gui.Messages;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import javax.swing.JTree;
import javax.swing.Timer;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

/**
 * FA / SVT auto-backup: every FA or SVT E-Sys reads from the vehicle is saved as a copy in E-Sys's data folder (Path.Home, e.g. H:\Data):
 * FA\FABak\SERIES_VIN7.xml and SVT\SVTBak\SERIES_VIN7.xml (E-Sys's own XML; the naming other tools use). A backup with different content is kept as
 * NAME_yyyyMMdd-HHmmss.xml first.
 *
 * <p>E-Sys keeps an FA or SVT document in a logic object that reports when the document is replaced. We listen to that; when it does, the matching file
 * handling tells whether the new document came from a file (skipped) or was read from the vehicle (saved). Watched: the FA and SVT editors of every
 * module, and the Coding module's "SVT Actual". The calculated SVT target isn't read from the vehicle and isn't saved.
 */
final class Backup {
  private final Esys esys;
  private final File home;
  /** logic -> its file handling */
  private final Map<AbstractLogicJaxb2, DefaultFileHandlingController> watched = Collections.synchronizedMap(new WeakHashMap<>());
  private final Set<AbstractLogicJaxb2> replaced = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
  /** E-Sys needs a moment to finish a module or a document: both wait until it has been quiet for a while */
  private final Timer look = once(400, this::look), save = once(500, this::save);

  Backup(Esys esys, File home) {
    this.esys = esys;
    this.home = home;
  }

  private static Timer once(int ms, Runnable r) {
    Timer t = new Timer(ms, e -> r.run());
    t.setRepeats(false);
    return t;
  }

  void start() {
    Ui.onAdded(JTree.class, t -> look.restart());        // a module's editors appear: look for documents to watch
    if (!Props.testedEsys()) Log.log("FA/SVT backup on untested E-Sys " + Props.versionText() + ": check FABak/SVTBak after a read");
    Log.log("FA/SVT backup on: " + home);
  }

  private static String kind(Object logic) { return logic instanceof FalLogic ? "FA" : "SVT"; }

  private void look() {
    Class<?> compare = Esys.find("com.bmw.esys.gui.svt.SvtCompareController");
    try {
      esys.walkModules((o, module) -> {
        if (compare != null && compare.isInstance(o)) watch(Esys.get(o, compare, "logicSvtActual"), Esys.get(o, compare, "fileHandlingActual"), "SVT Actual");
        else if (o instanceof AbstractTreeController) watch(((AbstractTreeController) o).getLogic(), Esys.get(o, AbstractTreeController.class, "fileHandling"),
            o.getClass().getSimpleName());
        return true;
      });
    } catch (Throwable e) {
      Log.log("FA/SVT backup: " + Log.why(e));
    }
  }

  private void watch(Object logic, Object files, String where) {
    if (!(logic instanceof FalLogic || logic instanceof SvtLogic) || !(files instanceof DefaultFileHandlingController)) return;
    AbstractLogicJaxb2 l = (AbstractLogicJaxb2) logic;
    if (watched.put(l, (DefaultFileHandlingController) files) != null) return;
    l.getChangeSupport().addPropertyChangeListener(e -> {
      replaced.add(l);
      save.restart();
    });
    Log.log("FA/SVT backup: watching " + kind(l) + " (" + where + ")");
  }

  /**
   * E-Sys's own text for "read from the vehicle" (gui.FRM, what DefaultFileHandlingController.openRead shows). Read on first use, never at start-up:
   * E-Sys's Messages keeps its first language, and an early read on a Windows that isn't English or German locks the whole GUI into German.
   */
  private String readText;

  private boolean readFromVehicle(DefaultFileHandlingController files) {
    Object proxy = Esys.get(files, DefaultFileHandlingController.class, "currentFile");
    Object file = proxy == null ? null : Esys.get(proxy, proxy.getClass(), "file"), text = proxy == null ? null : Esys.get(proxy, proxy.getClass(), "description");
    if (file instanceof File && ((File) file).exists()) return false;                          // opened from (or saved to) a file
    if (readText == null) {
      try { readText = String.valueOf(Messages.getString("gui.FRM")); } catch (Throwable e) { readText = ""; }
    }
    // a document without a file was read, generated or updated (e.g. an FA changed by the FA Helper's Apply): only a read comes from the vehicle
    return readText.isEmpty() || text == null || text.toString().isEmpty() || readText.equals(text.toString());
  }

  private void save() {
    List<AbstractLogicJaxb2> l;
    synchronized (replaced) {
      l = new ArrayList<>(replaced);
      replaced.clear();
    }
    for (AbstractLogicJaxb2 logic : l) {
      try {
        DefaultFileHandlingController files = watched.get(logic);
        if (files == null || logic.getModel() == null || !readFromVehicle(files)) continue;    // no model: closed
        String[] car = car(logic);
        if (car[0] == null || car[0].length() < 7) { Log.log("FA/SVT backup: " + kind(logic) + " read, but no VIN is known - not saved"); continue; }
        String xml = logic.marshal(), name = (car[1] == null ? "UNKNOWN" : car[1]) + "_" + car[0].substring(car[0].length() - 7);
        Ui.background("Backup", () -> write(kind(logic), name, xml));
      } catch (Throwable e) {
        Log.log("FA/SVT backup failed for " + kind(logic) + ": " + Log.why(e));
      }
    }
  }

  /** {VIN, series}, null where unknown. An SVT carries neither: they come from the connection, then from the vehicle's FA as E-Sys has it loaded. */
  private String[] car(AbstractLogicJaxb2 logic) {
    String[] c = { null, null };
    if (logic instanceof FalLogic) fill(c, logic.getModel());
    Object cp = esys.currentConnection();
    if (cp instanceof ConnectionProperties) {
      if (c[0] == null) c[0] = Text.blank(((ConnectionProperties) cp).getGatewayVin()) ? null : ((ConnectionProperties) cp).getGatewayVin();
      if (c[1] == null) c[1] = Text.blank(((ConnectionProperties) cp).getSeries()) ? null : ((ConnectionProperties) cp).getSeries();
    }
    if (c[0] != null && c[1] != null) return c;
    List<AbstractLogicJaxb2> all;
    synchronized (watched) { all = new ArrayList<>(watched.keySet()); }
    for (AbstractLogicJaxb2 l : all) if (l instanceof FalLogic) fill(c, l.getModel());
    return c;
  }

  private static void fill(String[] car, Object model) {
    if (!(model instanceof TFaList)) return;
    for (TFaList.Id i : ((TFaList) model).getId()) {
      if (i.getFa() == null || i.getFa().getHeader() == null || Text.blank(i.getFa().getHeader().getVinLong())) continue;
      if (car[0] == null) car[0] = i.getFa().getHeader().getVinLong();
      if (car[1] == null && i.getFa().getStandardFA() != null && !Text.blank(i.getFa().getStandardFA().getSeries())) car[1] = i.getFa().getStandardFA().getSeries();
      return;
    }
  }

  private synchronized void write(String kind, String name, String xml) throws Exception {
    File dir = new File(new File(home, kind), kind + "Bak"), target = new File(dir, name + ".xml");
    byte[] now = xml.getBytes(StandardCharsets.UTF_8);
    Files.createDirectories(dir.toPath());
    if (target.exists()) {
      if (same(Files.readAllBytes(target.toPath()), now)) { Log.log("FA/SVT backup: " + kind + " unchanged since the last backup (" + target + ")"); return; }
      File old = new File(dir, name + "_" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date(target.lastModified())) + ".xml");
      if (target.renameTo(old)) Log.log("FA/SVT backup: previous " + kind + " backup kept as " + old.getName());
      else Log.log("FA/SVT backup: could not keep the previous " + target.getName());
    }
    File tmp = new File(dir, name + ".xml.tmp");
    Files.write(tmp.toPath(), now);
    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
    Log.log("FA/SVT backup: saved " + kind + " read from the vehicle to " + target);
  }

  /**
   * The same document? Compared by meaning: element names, attributes in any order, text. The header (read date and time) and E-Sys's list bookkeeping
   * don't count, so reading an unchanged car again makes no new copy.
   */
  static boolean same(byte[] a, byte[] b) {
    try { return meaning(a).equals(meaning(b)); } catch (Exception e) { return false; }
  }

  private static String meaning(byte[] xml) throws Exception {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setNamespaceAware(true);
    StringBuilder sb = new StringBuilder();
    meaning(f.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement(), sb);
    return sb.toString();
  }

  private static String local(Node n) { return n.getLocalName() == null ? n.getNodeName() : n.getLocalName(); }

  private static void meaning(Node n, StringBuilder sb) {
    if (local(n).equals("header")) return;
    sb.append('<').append(local(n));
    NamedNodeMap at = n.getAttributes();
    TreeSet<String> l = new TreeSet<>();
    for (int i = 0; i < at.getLength(); i++) {
      Node a = at.item(i);
      if (!a.getNodeName().startsWith("xmlns") && !local(a).equals("noActivated") && !local(a).equals("no")) l.add(local(a) + "=" + a.getNodeValue());
    }
    sb.append(l).append('>');
    for (Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
      if (c.getNodeType() == Node.ELEMENT_NODE) meaning(c, sb);
      else if (c.getNodeType() == Node.TEXT_NODE) sb.append(c.getNodeValue().trim());
    }
    sb.append("</>");
  }
}
