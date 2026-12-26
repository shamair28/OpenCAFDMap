package openlauncher.agent;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/**
 * Makes room for E-Sys's drop-down list when a value is edited in one of its trees.
 *
 * <p>E-Sys 25.x and 26.x put the list into a row that is always 400 pixels wide (ValidatingTreeCellEditor.getCheckBox) and make the list as wide as its
 * longest entry. One that doesn't fit wraps to a second line, which nobody sees: the row looks empty and no other value can be chosen. BMW's bare names
 * are short enough, names with a value label often aren't. So the row gets as wide as it needs to be, as far as the window has room. E-Sys's editor itself
 * stays as it is.
 */
final class EditRow extends ContainerAdapter {
  @Override public void componentAdded(ContainerEvent e) {
    if (!(e.getChild() instanceof JPanel)) return;
    JPanel row = (JPanel) e.getChild();
    JComboBox<?> list = null;
    for (Component c : row.getComponents()) if (c instanceof JComboBox) list = (JComboBox<?>) c;
    if (list == null) return;
    JComboBox<?> found = list;
    JComponent tree = (JComponent) e.getContainer();
    // Swing gives the row its place right after this. What runs next still comes before anything is painted.
    SwingUtilities.invokeLater(() -> {
      if (row.getParent() == tree) fit(row, found, tree.getVisibleRect().x + tree.getVisibleRect().width - row.getX());
    });
  }

  /** @param room how wide the row can be before it leaves the visible part of the window */
  static void fit(JPanel row, JComboBox<?> list, int room) {
    int others = 0;
    for (Component c : row.getComponents()) if (c != list) others += c.getPreferredSize().width;
    Dimension d = list.getPreferredSize();
    int was = row.getWidth();
    if (others + d.width <= Math.min(was, room)) return;
    // with little room it keeps E-Sys's width: the entries are cut off then, but the list is there
    int width = Math.min(others + d.width, Math.max(room, Math.min(was, 400)));
    list.setPreferredSize(new Dimension(width - others, d.height));
    row.setPreferredSize(new Dimension(width, row.getPreferredSize().height));
    row.setSize(width, row.getHeight());
    row.doLayout();
    row.validate();
    row.repaint();
  }
}
