package openlauncher.agent;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.event.ContainerEvent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** Swing helpers of the agent and its tools. */
final class Ui {
  private Ui() { }

  private static final List<Consumer<Component>> ADDED = new CopyOnWriteArrayList<>();
  private static boolean listening;

  /** Calls {@code found} for every component of this kind the moment it is put into a window or panel (on the thread that does it). */
  static synchronized <C extends Component> void onAdded(Class<C> type, Consumer<C> found) {
    ADDED.add(c -> { if (type.isInstance(c)) found.accept(type.cast(c)); });
    if (listening) return;
    listening = true;
    Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
      if (e.getID() != ContainerEvent.COMPONENT_ADDED) return;
      Component c = ((ContainerEvent) e).getChild();
      for (Consumer<Component> f : ADDED) {
        try { f.accept(c); } catch (Throwable x) { Log.log("Window event error: " + Log.why(x)); }
      }
    }, AWTEvent.CONTAINER_EVENT_MASK);
  }

  interface Job { void run() throws Exception; }

  /** a daemon thread for work that would hold up the window */
  static void background(String name, Job job) {
    Thread t = new Thread(() -> {
      try { job.run(); } catch (Throwable e) { Log.log(name + ": " + Log.why(e)); }
    }, "OpenLauncher-" + name);
    t.setDaemon(true);
    t.start();
  }

  static void later(Runnable r) { SwingUtilities.invokeLater(r); }

  static GridBagConstraints cell(int x, int y, double weight, int width) {
    GridBagConstraints c = new GridBagConstraints();
    c.gridx = x;
    c.gridy = y;
    c.weightx = weight;
    c.gridwidth = width;
    c.fill = weight > 0 ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
    c.insets = new Insets(2, 4, 2, 4);
    c.anchor = GridBagConstraints.WEST;
    return c;
  }

  static DocumentListener onEdit(Runnable r) {
    return new DocumentListener() {
      @Override public void insertUpdate(DocumentEvent e) { r.run(); }

      @Override public void removeUpdate(DocumentEvent e) { r.run(); }

      @Override public void changedUpdate(DocumentEvent e) { }
    };
  }
}
