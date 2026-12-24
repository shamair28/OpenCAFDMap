package openlauncher.agent;

import com.bmw.esys.domain.AbstractLogicCommon;
import com.bmw.esys.gui.AbstractView;
import java.awt.Component;
import java.awt.Window;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/**
 * What differs between the windows of E-Sys versions, and the few private parts of E-Sys the tools need. Everything else in E-Sys has the same names and
 * signatures in 3.35, 25.10, 26.04 and 26.10 and is called directly (agent/stubs; {@link LinkCheck} tells whether another version has it all). Except its
 * documents and PsdZ, which are other classes in E-Sys 3.x: {@link Caf}, {@link Profile}, {@link Orders} and {@link Psdz} stand between them and the rest.
 *
 * <p>To support a version that moved things: add a subclass, choose it in {@link #detect()}, override what moved.
 */
abstract class Esys {
  /** E-Sys 3.x: the FDL module is the controller that sets values */
  static final class V3 extends Esys {
    V3() { super("com.bmw.esys.gui.control.EsysController", FDL_NODE_3); }

    @Override Object valueController(Object fdlModule) { return fdlModule; }

    @Override String valuePart() { return "com.bmw.esys.gui.coding.FDLController#setValue"; }
  }

  private static final String FDL_NODE_3 = "com.bmw.esys.gui.coding.FDLTreeNode";

  /** E-Sys 25.x: EsysController, FDLController behind the FDL module */
  static final class V25 extends Esys {
    V25() { super("com.bmw.esys.gui.control.EsysController", "com.bmw.esys.gui.fdl.Fdl1TreeNode"); }

    @Override Object valueController(Object fdlModule) throws Exception {
      return fdlModule.getClass().getMethod("getFDLController").invoke(fdlModule);
    }

    @Override String valuePart() { return "com.bmw.esys.gui.fdl.FDLModuleController#getFDLController"; }
  }

  /** From 26.04 on the GUI controllers and tree nodes have packages of their own; the FDL module keeps the tree controller that sets values private */
  static final class V26 extends Esys {
    V26() { super("com.bmw.esys.gui.control.guicontroller.EsysGUIController", "com.bmw.esys.gui.fdl.model.Fdl1TreeNode"); }

    @Override Object valueController(Object fdlModule) {
      return get(fdlModule, fdlModule.getClass(), "fdlTreeController");
    }

    @Override String valuePart() { return "com.bmw.esys.gui.fdl.controller.FdlEditorController#fdlTreeController"; }
  }

  private static final Esys INSTANCE = detect();

  private static Esys detect() {
    if (exists("com.bmw.esys.gui.control.guicontroller.EsysGUIController")) return new V26();
    if (exists("com.bmw.esys.gui.control.EsysController")) return exists(FDL_NODE_3) ? new V3() : new V25();
    return null;
  }

  /** null: an E-Sys whose windows we don't know (labels in trees may still work, the tools don't) */
  static Esys get() { return INSTANCE; }

  /** Looks a class up without running any of its code: E-Sys must do its own start-up in its own order. */
  static Class<?> find(String name) {
    try {
      return Class.forName(name, false, Esys.class.getClassLoader());
    } catch (ClassNotFoundException | LinkageError e) {
      return null;
    }
  }

  static boolean exists(String name) { return find(name) != null; }

  /** a method, public or not */
  private static Method method(Class<?> c, String name, Class<?>... parameters) {
    for (; c != null; c = c.getSuperclass()) {
      try {
        Method m = c.getDeclaredMethod(name, parameters);
        m.setAccessible(true);
        return m;
      } catch (NoSuchMethodException | LinkageError e) {
        // in a superclass
      }
    }
    return null;
  }

  static boolean hasMethod(String type, String name, Class<?>... parameters) { return method(find(type), name, parameters) != null; }

  /** Calls a method without parameters that isn't public or whose result type differs between E-Sys versions. */
  static Object call(Object on, String name) {
    Method m = method(on.getClass(), name);
    if (m == null) throw new IllegalStateException("this E-Sys has no " + on.getClass().getName() + "." + name);
    try {
      return m.invoke(on);
    } catch (InvocationTargetException e) {
      throw e.getCause() instanceof RuntimeException ? (RuntimeException) e.getCause() : new IllegalStateException(e.getCause());
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  private final Class<?> controllerClass;
  private final Class<?> fdlNodeClass;
  private volatile MethodHandle setValueList;

  private Esys(String controller, String fdlNode) {
    controllerClass = find(controller);
    fdlNodeClass = find(fdlNode);
  }

  /** the controller of the open FDL module whose setValue(wrapper, value) sets a value like an edit by hand */
  abstract Object valueController(Object fdlModule) throws Exception;

  // ---------------------------------------------------------------- the main window

  /** E-Sys's main controller, or null while E-Sys is still starting */
  Object controller() { return get(null, controllerClass, "instance"); }

  JFrame frame() {
    Object c = controller(), f = c == null ? null : get(c, controllerClass, "esysFrame");
    return f instanceof JFrame ? (JFrame) f : null;
  }

  private Field currentViewField;

  private Field currentViewField() throws ReflectiveOperationException {
    if (currentViewField == null) {
      Field f = Class.forName("com.bmw.esys.gui.control.EsysFrame").getDeclaredField("currentView");
      f.setAccessible(true);
      currentViewField = f;
    }
    return currentViewField;
  }

  /** what E-Sys shows in its content area */
  Component currentView() throws ReflectiveOperationException { return (Component) currentViewField().get(frame()); }

  /** tells E-Sys which view is in its content area, after putting it there */
  void setCurrentView(Component view) throws ReflectiveOperationException { currentViewField().set(frame(), view); }

  /** Shows a view in E-Sys's content area exactly as E-Sys swaps module views, so clicking any E-Sys section afterwards swaps it out normally. */
  void show(Component view) throws ReflectiveOperationException {
    AbstractView.replace(currentView(), view);
    setCurrentView(view);
    view.setVisible(true);                              // E-Sys hides the view it switches away from (EsysFrame.setCurrentViewVisible)
    Window w = SwingUtilities.getWindowAncestor(view);
    if (w != null) { w.validate(); w.repaint(); }
  }

  /** module id -> its controller, for the modules opened so far */
  Map<?, ?> modules() {
    Object c = controller();
    Object m = c == null ? null : get(c, controllerClass, "cacheModules");
    return m instanceof Map ? (Map<?, ?>) m : Collections.emptyMap();
  }

  String currentModule() { return String.valueOf(get(controller(), controllerClass, "currentModule")); }

  void openModule(String id, String section, Map<?, ?> params) throws ReflectiveOperationException {
    controllerClass.getMethod("openModule", String.class, String.class, Map.class).invoke(null, id, section, params);
  }

  /** the connection E-Sys's window has, as its properties object */
  Object currentConnection() {
    Object c = controller();
    return c == null ? null : get(c, controllerClass, "currentConnection");
  }

  // ---------------------------------------------------------------- the navigation bar

  /** the bar with E-Sys's sections; null: this E-Sys has none we know */
  static final Class<?> BAR = exists("com.bmw.esys.gui.outlookbar.OutlookBarPanel") ? find("com.bmw.esys.gui.outlookbar.OutlookBarPanel")
      : find("com.bmw.esys.gui.outlookbar.JOutlookBar");

  static void addBar(JPanel bar, String name, JComponent content) throws ReflectiveOperationException {
    BAR.getMethod("addBar", String.class, JComponent.class).invoke(bar, name, content);
  }

  /** opens the last section */
  static void showLastBar(JPanel bar) throws ReflectiveOperationException {
    Object bars = get(bar, BAR, "bars");
    if (bars instanceof Map) BAR.getMethod("setVisibleBar", int.class).invoke(bar, ((Map<?, ?>) bars).size() - 1);
  }

  // ---------------------------------------------------------------- the FDL editor

  /** Sets a value in the open FDL editor through E-Sys's own controller: E-Sys marks the NCD as changed and does the rest. */
  void setFdlValue(Object wrapper, Object value) throws Exception {
    Object module = modules().get("FDLEditor"), c = module == null ? null : valueController(module);
    if (c == null) throw new IllegalStateException("E-Sys's FDL editor isn't open");
    for (Class<?> k = c.getClass(); k != null; k = k.getSuperclass()) {
      for (Method m : k.getDeclaredMethods()) {
        Class<?>[] p = m.getParameterTypes();
        if (!m.getName().equals("setValue") || p.length != 2 || !p[0].isInstance(wrapper) || p[1] != Object.class) continue;
        m.setAccessible(true);
        try {
          m.invoke(c, wrapper, value);
        } catch (InvocationTargetException e) {
          throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
        return;
      }
    }
    throw new NoSuchMethodException(c.getClass().getName() + ".setValue");
  }

  /** E-Sys fills the drop-down list of a read value when it builds the tree. After renaming, this fills it again with the new names. */
  void refreshValueList(Object valueNode) throws Throwable {
    MethodHandle h = setValueList;
    if (h == null) {
      if (fdlNodeClass == null) return;
      Class<?> node = Class.forName("com.bmw.esys.gui.component.DefaultValidatingTreeNode");
      h = MethodHandles.lookup().unreflect(fdlNodeClass.getMethod("setInterpretationSelectionList", node))
          .asType(java.lang.invoke.MethodType.methodType(void.class, Object.class));
      setValueList = h;
    }
    h.invokeExact(valueNode);
  }

  // ---------------------------------------------------------------- private parts

  /** The private fields and methods of E-Sys the agent reads by name, as "class#name", for {@link LinkCheck}: the compiler can't know about them. */
  List<String> privateParts() {
    List<String> l = new ArrayList<>();
    String gui = "com.bmw.esys.gui.", none = "(unknown)";
    String controller = controllerClass == null ? none : controllerClass.getName();
    for (String f : new String[] { "instance", "cacheModules", "currentConnection", "esysFrame", "currentModule", "openModule" }) l.add(controller + "#" + f);
    l.add((fdlNodeClass == null ? none : fdlNodeClass.getName()) + "#setInterpretationSelectionList");
    l.add(gui + "control.EsysFrame#currentView");
    if (!(this instanceof V3)) l.add(gui + "control.Framework#isDarkMode");             // 3.x has no dark mode
    for (String m : new String[] { "addBar", "setVisibleBar", "bars" }) l.add((BAR == null ? none : BAR.getName()) + "#" + m);
    l.add(gui + "outlookbar.OutlookView#currentSelection");
    l.add(gui + "outlookbar.OutlookView#deselect");
    l.add(gui + "AbstractTreeController#fileHandling");
    l.add(gui + "AbstractTreeController#getLogic");
    l.add(gui + "DefaultFileHandlingController#currentFile");
    l.add(gui + "DefaultFileHandlingController$FileProxy#file");
    l.add(gui + "DefaultFileHandlingController$FileProxy#description");
    l.add(gui + "svt.SvtCompareController#logicSvtActual");
    l.add(gui + "svt.SvtCompareController#fileHandlingActual");
    if (!(this instanceof V3)) {
      l.add("com.bmw.esys.domain.control.ConnectionLogic#connectionVin");
      l.add("com.bmw.esys.domain.psdz.PsdzLogic#" + Psdz25.TARGET);
    }
    l.add("com.bmw.esys.domain.jaxb.svt.TDiagnosticAddress#getPhysicalOffset");         // text in newer versions, a number in 3.x
    if (this instanceof V3) for (String m : new String[] { "psdz.Psdz#getRoot", "fa.FalLogic#getActivatedFa" }) l.add("com.bmw.esys.domain." + m);
    l.add("com.bmw.esys.commons.PropertyManager#esysPropertiesApp");
    l.add(valuePart());
    return l;
  }

  /** where {@link #valueController} finds the controller */
  abstract String valuePart();

  /** the logic object behind an editor, which holds its document; null: none */
  static AbstractLogicCommon logic(Object treeController) {
    try {
      Object l = call(treeController, "getLogic");                     // not public in E-Sys 3.x
      return l instanceof AbstractLogicCommon ? (AbstractLogicCommon) l : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** a private field's value (declared in {@code c} or a superclass), or null */
  static Object get(Object obj, Class<?> c, String name) {
    for (; c != null; c = c.getSuperclass()) {
      try {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(obj);
      } catch (NoSuchFieldException e) {
        // in a superclass
      } catch (Exception e) {
        return null;
      }
    }
    return null;
  }

  interface Visitor {
    /** @return false: don't look inside this one */
    boolean visit(Object o, String module);
  }

  private static final Map<Class<?>, List<Field>> GUI_FIELDS = new ConcurrentHashMap<>();

  private static List<Field> guiFields(Class<?> c) {
    List<Field> l = GUI_FIELDS.get(c);
    if (l != null) return l;
    l = new ArrayList<>();
    for (Class<?> k = c; k != null && k.getName().startsWith("com.bmw.esys.gui"); k = k.getSuperclass()) {
      for (Field f : k.getDeclaredFields()) {
        if (f.getType().isPrimitive() || f.getType() == String.class || Modifier.isStatic(f.getModifiers())) continue;
        try { f.setAccessible(true); l.add(f); } catch (RuntimeException e) { /* not ours to see */ }
      }
    }
    GUI_FIELDS.put(c, l);
    return l;
  }

  /** Visits the controllers of the opened modules and what they hold (E-Sys GUI objects, up to three levels down). */
  void walkModules(Visitor v) {
    Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    ArrayDeque<Object[]> queue = new ArrayDeque<>();
    for (Map.Entry<?, ?> e : new ArrayList<>(modules().entrySet())) queue.add(new Object[] { e.getValue(), 0, String.valueOf(e.getKey()) });
    while (!queue.isEmpty()) {
      Object[] e = queue.poll();
      Object o = e[0];
      int depth = (Integer) e[1];
      if (o == null || !seen.add(o) || !v.visit(o, (String) e[2]) || depth >= 3) continue;
      for (Field f : guiFields(o.getClass())) {
        Object x;
        try { x = f.get(o); } catch (Exception ex) { continue; }
        if (x != null && x.getClass().getName().startsWith("com.bmw.esys.gui")) queue.add(new Object[] { x, depth + 1, e[2] });
      }
    }
  }
}
