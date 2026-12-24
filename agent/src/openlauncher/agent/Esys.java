package openlauncher.agent;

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
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * What differs between E-Sys versions, and the few private parts of E-Sys the tools need. Everything else in E-Sys has the same names and signatures in
 * 25.10, 26.04 and 26.10 and is called directly (agent/stubs; {@link LinkCheck} tells whether another version has it all).
 *
 * <p>To support a version that moved things: add a subclass, choose it in {@link #detect()}, override what moved.
 */
abstract class Esys {
  /** E-Sys up to 25.x: EsysController, FDLController behind the FDL module */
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
    if (exists("com.bmw.esys.gui.control.EsysController")) return new V25();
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
    Object c = controller();
    if (c == null) return null;
    try {
      Object f = controllerClass.getMethod("getEsysFrame").invoke(c);
      return f instanceof JFrame ? (JFrame) f : null;
    } catch (ReflectiveOperationException e) {
      return null;
    }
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

  String currentModule() throws ReflectiveOperationException {
    return String.valueOf(controllerClass.getMethod("getCurrentModule").invoke(controller()));
  }

  void openModule(String id, String section, Map<?, ?> params) throws ReflectiveOperationException {
    controllerClass.getMethod("openModule", String.class, String.class, Map.class).invoke(null, id, section, params);
  }

  /** the connection E-Sys's window has, as its properties object */
  Object currentConnection() {
    Object c = controller();
    return c == null ? null : get(c, controllerClass, "currentConnection");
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
    for (String f : new String[] { "instance", "cacheModules", "currentConnection", "getEsysFrame", "getCurrentModule", "openModule" }) l.add(controller + "#" + f);
    l.add((fdlNodeClass == null ? none : fdlNodeClass.getName()) + "#setInterpretationSelectionList");
    l.add(gui + "control.EsysFrame#currentView");
    l.add(gui + "control.Framework#isDarkMode");
    l.add(gui + "outlookbar.OutlookBarPanel#bars");
    l.add(gui + "outlookbar.OutlookView#currentSelection");
    l.add(gui + "outlookbar.OutlookView#deselect");
    l.add(gui + "AbstractTreeController#fileHandling");
    l.add(gui + "DefaultFileHandlingController#currentFile");
    l.add(gui + "DefaultFileHandlingController$FileProxy#file");
    l.add(gui + "DefaultFileHandlingController$FileProxy#description");
    l.add(gui + "svt.SvtCompareController#logicSvtActual");
    l.add(gui + "svt.SvtCompareController#fileHandlingActual");
    l.add("com.bmw.esys.domain.control.ConnectionLogic#connectionVin");
    l.add("com.bmw.esys.commons.PropertyManager#esysPropertiesApp");
    l.add(valuePart());
    return l;
  }

  /** where {@link #valueController} finds the controller */
  abstract String valuePart();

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
