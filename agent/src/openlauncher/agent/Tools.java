package openlauncher.agent;

import com.bmw.esys.gui.outlookbar.OutlookBarPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.HierarchyEvent;
import java.awt.geom.Line2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import javax.swing.border.BevelBorder;

/**
 * The "OpenLauncher" section in E-Sys's navigation bar, with our tools:
 * <pre>
 *   Compare NCD   two NCD files side by side, with BMW / community names          ({@link CompareNcd})
 *   Cheat Sheet   E-Sys's FDL Editor with cheat sheets                            ({@link CheatSheet})
 *   FA Helper     vehicle order editor checked against data\fa\ and E-Sys's PsdZ  ({@link FaHelper})
 *   DTC           read the car's faults and clear them after coding               ({@link Dtc})
 * </pre>
 * Nothing here writes coding data or NCDs. The only request that changes the car is DTC's "Clear all faults", after the user confirms it.
 */
final class Tools {
  private static final String NAME = "OpenLauncher";

  /** a tool: its button, and how its view is made and shown */
  private final class Tool {
    final String id, name, tip;
    final Icon icon;
    final Supplier<JComponent> view;
    JButton button;
    JComponent shown;

    Tool(String id, String name, String tip, Icon icon, Supplier<JComponent> view) {
      this.id = id; this.name = name; this.tip = tip; this.icon = icon; this.view = view;
    }

    void open() {
      try {
        if (view == null) {
          cheat.open();
          track(cheat.view());
        } else {
          if (shown == null) shown = view.get();
          esys.show(shown);
          track(shown);
        }
        select(this);
      } catch (Throwable e) {
        Log.log("OpenLauncher tool '" + id + "' failed: " + Log.why(e));
      }
    }

    private JComponent tracked;

    /** When an E-Sys module takes over, our selection mark goes, as E-Sys does for its own. */
    private void track(JComponent c) {
      if (tracked == c) return;
      tracked = c;
      c.addHierarchyListener(e -> {
        if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !c.isShowing() && selected == this) select(null);
      });
    }
  }

  private final Esys esys;
  private final Map<String, Tool> tools = new LinkedHashMap<>();
  private final CheatSheet cheat;
  private OutlookBarPanel bar;
  private Tool selected;

  Tools(Esys esys, Names names, TreeWatch trees) {
    this.esys = esys;
    CompareNcd compare = new CompareNcd(names);
    add("compare", Props.tr("Compare NCD", "比较 NCD"), Props.tr("Compare two NCD files side by side (Open CAFD Map)", "并排比较两个 NCD 文件（Open CAFD Map）"),
        icon(Tools::pages), compare::build);
    cheat = new CheatSheet(esys, trees, this::selectOurBar);
    add("cheat", Props.tr("Cheat Sheet", "速查表"), Props.tr("FDL Editor with community cheat sheets, checked against the open CAFD",
        "带社区速查表的 FDL 编辑器，并对照当前打开的 CAFD 检查"), icon(Tools::sheet), null);
    java.io.File data = Props.dir("root") == null ? null : new java.io.File(Props.dir("root"), "data");
    if (data != null && new java.io.File(data, "fa").isDirectory()) {
      FaHelper fa = new FaHelper(esys, data);
      add("fahelper", Props.tr("FA Helper", "FA 助手"), Props.tr("Vehicle order (FA / VO) editor: options checked against the type key, conflicts and the CAFDs your "
          + "psdzdata has", "车辆订单（FA / VO）编辑器：检查型号配置、冲突和本地 CAFD"), icon(Tools::order), fa::build);
    } else {
      Log.log("FA Helper not added: no data\\fa\\ tables (Check for updates in OpenLauncher)");
    }
    if (data != null && new java.io.File(data, "dtc").isDirectory()) {
      Dtc dtc = new Dtc(esys, data);
      add("dtc", Props.tr("DTC", "故障码"), Props.tr("Read and clear fault codes", "读取并清除故障码"), icon(Tools::lamp), dtc::build);
    } else {
      Log.log("DTC not added: no data\\dtc\\ tables (Check for updates in OpenLauncher)");
    }
  }

  private void add(String id, String name, String tip, Icon icon, Supplier<JComponent> view) {
    tools.put(id, new Tool(id, name, tip, icon, view));
  }

  /** Adds our section once E-Sys's window is up and its own sections are in the bar. */
  void start() {
    Ui.onAdded(OutlookBarPanel.class, p -> {
      if (p.isShowing()) { Ui.later(() -> install(p)); return; }
      p.addHierarchyListener(new java.awt.event.HierarchyListener() {
        @Override public void hierarchyChanged(HierarchyEvent e) {
          if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0 || !p.isShowing()) return;
          p.removeHierarchyListener(this);
          Ui.later(() -> install(p));
        }
      });
    });
  }

  private void install(OutlookBarPanel p) {
    if (bar != null) return;
    bar = p;
    try {
      p.addBar(NAME, section(dark() ? new Color(0x3C, 0x3F, 0x41) : new Color(0xA0, 0xA0, 0xA3)));
      StringBuilder n = new StringBuilder();
      for (Tool t : tools.values()) n.append(n.length() == 0 ? "" : ", ").append(t.name);
      Log.log("OpenLauncher section added to E-Sys (" + n + ")");
    } catch (Throwable e) {
      Log.log("OpenLauncher section could not be added: " + Log.why(e));
    }
  }

  private JPanel section(Color bg) {
    JPanel p = new JPanel();
    p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
    p.setBackground(bg);
    p.setOpaque(true);
    p.add(Box.createVerticalStrut(6));
    for (Tool t : tools.values()) {
      if (p.getComponentCount() > 1) p.add(Box.createVerticalStrut(10));
      p.add(button(t));
    }
    p.add(Box.createVerticalGlue());
    return p;
  }

  /** A tool entry built like E-Sys's own (OutlookView$OutlookButtonPanel): an icon button with an empty border and the name below it. */
  private JPanel button(Tool t) {
    JPanel p = new JPanel();
    p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
    p.setOpaque(false);
    p.setAlignmentX(Component.CENTER_ALIGNMENT);
    JButton b = new JButton(t.icon);
    b.setOpaque(false);
    b.setFocusPainted(false);
    b.setBorder(BorderFactory.createEmptyBorder());
    b.setAlignmentX(Component.CENTER_ALIGNMENT);
    b.setToolTipText(t.tip);
    b.setName("openlauncher." + t.id);
    b.addActionListener(e -> t.open());
    JLabel l = new JLabel(t.name);
    l.setAlignmentX(Component.CENTER_ALIGNMENT);
    l.setForeground(dark() ? new Color(0xE0, 0xE0, 0xE0) : Color.BLACK);
    p.add(b);
    p.add(Box.createVerticalStrut(2));
    p.add(l);
    t.button = b;
    return p;
  }

  // ---------------------------------------------------------------- selection marks

  /** The open tool gets E-Sys's own selection mark (a lowered bevel, OutlookView.selectButton). */
  private void select(Tool t) {
    for (Tool x : tools.values()) {
      if (x.button == null) continue;
      x.button.setBorder(x == t ? BorderFactory.createCompoundBorder(BorderFactory.createBevelBorder(BevelBorder.LOWERED), BorderFactory.createEmptyBorder(2, 3, 2, 3))
          : BorderFactory.createEmptyBorder());
      x.button.repaint();
    }
    selected = t;
    if (t == null) return;
    deselectEsys();
    // E-Sys can mark its own module a moment later (the Cheat Sheet opens E-Sys's FDL Editor first)
    Timer later = new Timer(400, e -> { if (selected == t) deselectEsys(); });
    later.setRepeats(false);
    later.start();
  }

  /** E-Sys's section bar (OutlookView) keeps a selection of its own: its button is unmarked while one of our tools is open. */
  private void deselectEsys() {
    Class<?> ov = Esys.find("com.bmw.esys.gui.outlookbar.OutlookView");
    if (ov == null || bar == null) return;
    for (Component p = bar.getParent(); p != null; p = p.getParent()) {
      if (!ov.isInstance(p)) continue;
      try {
        Field f = ov.getDeclaredField("currentSelection");
        f.setAccessible(true);
        Object sel = f.get(p);
        if (sel == null) return;
        Method m = ov.getDeclaredMethod("deselect", String.class);
        m.setAccessible(true);
        m.invoke(p, sel);
        f.set(p, null);
      } catch (ReflectiveOperationException | RuntimeException e) {
        // only a mark
      }
      return;
    }
  }

  private void selectOurBar() {
    Object bars = bar == null ? null : Esys.get(bar, OutlookBarPanel.class, "bars");
    if (bars instanceof Map) bar.setVisibleBar(((Map<?, ?>) bars).size() - 1);
  }

  /** E-Sys's own switch (Framework.isDarkMode) */
  static boolean dark() {
    return Boolean.TRUE.equals(Esys.get(null, Esys.find("com.bmw.esys.gui.control.Framework"), "isDarkMode"));
  }

  // ---------------------------------------------------------------- icons (drawn, so nothing is shipped or borrowed), on a 32 x 32 grid

  private static Icon icon(BiConsumer<Graphics2D, Void> paint) {
    BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = img.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    paint.accept(g, null);
    g.dispose();
    return new ImageIcon(img);
  }

  private static void box(Graphics2D g, Color fill, Color edge, double x, double y, double w, double h, double arc) {
    g.setColor(fill);
    g.fill(new RoundRectangle2D.Double(x, y, w, h, arc, arc));
    g.setColor(edge);
    g.setStroke(new BasicStroke(1.2f));
    g.draw(new RoundRectangle2D.Double(x, y, w, h, arc, arc));
  }

  private static void line(Graphics2D g, Color c, double width, double x1, double y1, double x2, double y2) {
    g.setColor(c);
    g.setStroke(new BasicStroke((float) width));
    g.draw(new Line2D.Double(x1, y1, x2, y2));
  }

  private static final Color EDGE = new Color(0x55, 0x55, 0x55), GREY = new Color(0x9A, 0x9A, 0x9A), LAMP_EDGE = new Color(0x50, 0x50, 0x58);

  private static void pages(Graphics2D g, Void v) {
    page(g, 2, 3, GREY, new Color(0x2A, 0x78, 0xD6), GREY, GREY);
    page(g, 15, 9, GREY, new Color(0xD9, 0x30, 0x25), GREY, new Color(0xD9, 0x30, 0x25));
  }

  private static void page(Graphics2D g, int x, int y, Color... lines) {
    box(g, Color.WHITE, EDGE, x, y, 15, 20, 3);
    for (int i = 0; i < lines.length; i++) line(g, lines[i], 2, x + 3, y + 5 + i * 4, x + 12, y + 5 + i * 4);
  }

  private static void sheet(Graphics2D g, Void v) {
    box(g, Color.WHITE, EDGE, 5, 3, 20, 26, 3);
    for (int i = 0; i < 4; i++) {
      double y = 9 + i * 5.5;
      line(g, new Color(0x0B, 0x7A, 0x3E), 1.8, 8, y, 9.5, y + 1.5);
      line(g, new Color(0x0B, 0x7A, 0x3E), 1.8, 9.5, y + 1.5, 12, y - 1.5);
      line(g, GREY, 1.8, 14, y, 22, y);
    }
  }

  private static void order(Graphics2D g, Void v) {
    box(g, new Color(0xF4, 0xF4, 0xF6), LAMP_EDGE, 5, 3, 22, 26, 3);
    for (int i = 0; i < 4; i++) {
      double y = 8 + i * 5.5;
      g.setColor(i == 2 ? new Color(0xB4, 0x23, 0x18) : new Color(0x0B, 0x7A, 0x3E));
      g.fill(new Rectangle2D.Double(8, y, 3.5, 3.5));
      g.setColor(new Color(0x70, 0x70, 0x78));
      g.fill(new Rectangle2D.Double(13.5, y + 1, 10.5, 1.6));
    }
  }

  /** an engine-warning style lamp: amber body with a dark exclamation mark */
  private static void lamp(Graphics2D g, Void v) {
    box(g, new Color(0xF2, 0xA9, 0x00), LAMP_EDGE, 4, 7, 24, 18, 7);
    g.setColor(new Color(0x30, 0x30, 0x34));
    g.fill(new RoundRectangle2D.Double(14.5, 10, 3, 9, 2, 2));
    g.fill(new Ellipse2D.Double(14.5, 20.5, 3, 3));
  }
}
