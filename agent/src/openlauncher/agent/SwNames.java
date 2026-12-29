package openlauncher.agent;

import java.awt.Component;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicTreeUI;

/**
 * BMW's own names of hardware, software and bootloaders, next to their numbers in E-Sys's trees: {@code SWFK_00009C9D_070_130_010
 * [G20_B46B20O1_AWD_USA_SULEV30_190kW_400Nm_SND_PVL]}.
 *
 * <p>Every tree of E-Sys draws its rows with a label that Swing gives the text of one row after the other, and the label reports each change. The name is
 * added there, so it's in every editor, and the row is measured with it. It's only on the screen: the tree, its nodes and the SVT or TAL behind them stay as
 * they are, and nothing of it can end up in a file.
 *
 * <p>The SGBM number is enough: no two classes share one (0 of 26,374 numbers in KIS), and a part keeps its name from version to version.
 */
final class SwNames implements PropertyChangeListener {
  /** in data/, made by {@link SwDump}: number, tab, name */
  static final String FILE = "sw_names.tsv.gz";

  /** "BTLD_00004295_001_045_001", a file name (cafd_00002742.caf.002_185_040) or a TAL line (SwDeploy_SWFL_00005D55_070_130_005) at the start of a row */
  private static final Pattern PART = Pattern.compile("\\s*(?:(?:[A-Za-z]+_)?(?:HWEL|HWAP|HWFR|GWTB|CAFD|BTLD|FLSL|SWFL|SWFF|SWPF|ONPS|IBAD|SWFK|FAFP|FCFA|SWFS|TLRT|TPRG|BLUP|FLUP"
      + "|ENTD|NAVD|FCFN|SWUP|SWIP)[_ ]|(ID=))([0-9A-F]{8})(?![0-9A-F]).*", Pattern.CASE_INSENSITIVE);

  private volatile Map<Integer, String> names = Collections.emptyMap();
  /** property of a row's label: the tree it draws */
  private static final String TREE = "openlauncher.tree";

  private final Set<JTree> trees = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
  /** we are changing the text ourselves (on Swing's thread) */
  private boolean adding;

  void load(File file) throws IOException {
    if (!file.isFile()) { Log.log("Software names off: " + file.getName() + " is missing"); return; }
    names = read(file);
    Log.log("Software names: " + names.size() + " parts");
    List<JTree> open;
    synchronized (trees) { open = new ArrayList<>(trees); }
    SwingUtilities.invokeLater(() -> { for (JTree t : open) measure(t); });
  }

  static Map<Integer, String> read(File file) throws IOException {
    Map<Integer, String> m = new HashMap<>(60000);
    try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(new FileInputStream(file)), StandardCharsets.UTF_8))) {
      for (String l; (l = r.readLine()) != null; ) {
        int tab = l.indexOf('\t');
        if (tab == 8 && l.charAt(0) != '#') m.put(Integer.parseUnsignedInt(l.substring(0, 8), 16), l.substring(9));
      }
    }
    return m;
  }

  void watch(JTree tree) {
    trees.add(tree);
    tree.addPropertyChangeListener(JTree.CELL_RENDERER_PROPERTY, e -> { listen(tree); measure(tree); });
    listen(tree);
    if (!names.isEmpty()) measure(tree);
  }

  private void listen(JTree tree) {
    if (!(tree.getCellRenderer() instanceof JLabel)) return;
    JLabel row = (JLabel) (Component) tree.getCellRenderer();
    row.removePropertyChangeListener("text", this);            // one label can serve several trees
    row.addPropertyChangeListener("text", this);
    row.putClientProperty(TREE, tree);
  }

  /** Swing remembers how wide each row is: have it look again. */
  private static void measure(JTree tree) {
    if (!(tree.getUI() instanceof BasicTreeUI) || tree.getRowCount() == 0) return;
    BasicTreeUI ui = (BasicTreeUI) tree.getUI();
    ui.setLeftChildIndent(ui.getLeftChildIndent());
    tree.repaint();
  }

  @Override public void propertyChange(PropertyChangeEvent e) {
    if (adding || !(e.getNewValue() instanceof String)) return;
    JLabel row = (JLabel) e.getSource();
    String text = named((String) e.getNewValue(), numbersOnly(row.getClientProperty(TREE)));
    if (text == null) return;
    adding = true;
    try { row.setText(text); } finally { adding = false; }
  }

  /** The TAL editor lists some parts as "SgbmIdentifier" with the number in a row of its own. In an SVT the row above that one has the name already. */
  private static boolean numbersOnly(Object tree) {
    Object root = tree instanceof JTree && ((JTree) tree).getModel() != null ? ((JTree) tree).getModel().getRoot() : null;
    return root != null && root.getClass().getSimpleName().startsWith("Tal");
  }

  /**
   * the row's text with the part's name, or null if it isn't a part or has no name
   *
   * @param numbers also rows that are only a number ("ID=00005D55")
   */
  String named(String text, boolean numbers) {
    if (names.isEmpty() || text.length() < 11 || text.indexOf('_') < 0 && text.indexOf('=') < 0) return null;
    Matcher m = PART.matcher(text);
    if (!m.matches() || m.group(1) != null && !numbers) return null;
    String name = names.get(Integer.parseUnsignedInt(m.group(2), 16));
    return name == null ? null : text + " [" + name + "]";
  }
}
