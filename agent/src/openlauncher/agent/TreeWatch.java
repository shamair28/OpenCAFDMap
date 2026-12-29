package openlauncher.agent;

import com.bmw.esys.gui.component.DefaultValidatingTreeNode;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicTreeUI;

/**
 * Labels CAFDs and vehicle profiles the moment E-Sys shows them.
 *
 * <p>E-Sys puts an opened document on screen with {@code tree.setModel(...)} (AbstractTreeController.TreeFileHandlingController.showInView). Swing
 * reports that change right away, on the same thread, before anything is painted: so the names are there the first time the tree is drawn, and nothing
 * has to look at E-Sys's windows again and again.
 */
final class TreeWatch implements PropertyChangeListener {
  private final Names names;
  private final Set<JTree> trees = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
  private final boolean labels;
  private final SwNames parts;
  /** told when a tree shows another document, or its document got new names (the Cheat Sheet follows the FDL editor with it) */
  final List<java.util.function.Consumer<JTree>> listeners = new CopyOnWriteArrayList<>();

  /** @param labels false: only tell the listeners, leave E-Sys's names as they are (Launch options) */
  TreeWatch(Names names, boolean labels) {
    this.names = names;
    this.labels = labels;
    parts = labels ? new SwNames() : null;
  }

  void start() {
    Ui.onAdded(JTree.class, this::watch);
    if (!labels) return;
    Ui.background("Software names", () -> parts.load(new java.io.File(new java.io.File(Props.dir("root"), "data"), SwNames.FILE)));
    if (names.onDemand != null) names.onDemand.built = this::check;
    Thread t = new Thread(() -> {
      while (true) {
        try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
        check();
      }
    }, "OpenLauncher-Watch");
    t.setDaemon(true);
    t.setPriority(Thread.MIN_PRIORITY);
    t.start();
  }

  private void watch(JTree tree) {
    if (!trees.add(tree)) return;
    tree.addPropertyChangeListener(JTree.TREE_MODEL_PROPERTY, this);
    if (labels) {
      tree.addContainerListener(new EditRow());
      parts.watch(tree);
    }
    show(tree);
  }

  @Override public void propertyChange(PropertyChangeEvent e) { show((JTree) e.getSource()); }

  static Object document(JTree tree) {
    Object root = tree.getModel() == null ? null : tree.getModel().getRoot();
    return root instanceof DefaultValidatingTreeNode ? ((DefaultValidatingTreeNode) root).getUserObjectNoWrapper() : null;
  }

  /**
   * In the background: has a definition of something that's open appeared or changed (built on demand, or new names from "Update definitions")? Only
   * the file's time is looked at. It also catches a document that got into a tree some other way.
   */
  private void check() {
    List<JTree> now;
    synchronized (trees) { now = new ArrayList<>(trees); }
    for (JTree t : now) {
      try {
        Object d = document(t);
        Caf caf = Caf.MODEL.caf(d);
        Profile fp = caf != null ? null : Profile.of(d);
        if (caf != null ? !names.stale(caf) : fp == null || !names.stale(fp)) continue;
        if (caf != null) names.prepare(caf);
        SwingUtilities.invokeLater(() -> show(t));
      } catch (Throwable e) {
        // E-Sys was changing the tree just now: the next round looks again
      }
    }
  }

  private void show(JTree tree) {
    try {
      Object d = labels ? document(tree) : null;
      Caf caf = Caf.MODEL.caf(d);
      Profile fp = caf != null ? null : Profile.of(d);
      if (caf != null ? names.label(caf) : fp != null && names.label(fp)) refresh(tree);
      for (java.util.function.Consumer<JTree> l : listeners) l.accept(tree);
    } catch (Throwable e) {
      Log.log("Labelling error: " + Log.why(e));
    }
  }

  /** The tree's nodes show the names of the objects behind them: only the value lists and the remembered row sizes have to be made again. */
  static void refresh(JTree tree) throws Throwable {
    Esys esys = Esys.get();
    if (esys != null) valueLists((DefaultValidatingTreeNode) tree.getModel().getRoot(), esys);
    if (tree.getUI() instanceof BasicTreeUI) {
      BasicTreeUI ui = (BasicTreeUI) tree.getUI();
      ui.setLeftChildIndent(ui.getLeftChildIndent());          // Swing's public way to have every row measured again
    }
    tree.treeDidChange();
  }

  private static void valueLists(DefaultValidatingTreeNode node, Esys esys) throws Throwable {
    for (int i = 0, n = node.getChildCount(); i < n; i++) {
      if (!(node.getChildAt(i) instanceof DefaultValidatingTreeNode)) continue;
      DefaultValidatingTreeNode child = (DefaultValidatingTreeNode) node.getChildAt(i);
      Object o = child.getUserObjectNoWrapper();
      if (Caf.MODEL.isRead(o)) {
        if (child.getChildCount() > 0) {
          try { esys.refreshValueList(child.getChildAt(0)); } catch (RuntimeException e) { /* a node without a list */ }
        }
      } else if (!Caf.MODEL.isValue(o) && child.getChildCount() > 0) {
        valueLists(child, esys);
      }
    }
  }
}
