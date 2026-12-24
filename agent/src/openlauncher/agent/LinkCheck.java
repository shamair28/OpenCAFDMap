package openlauncher.agent;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.net.JarURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Does this E-Sys have everything the agent uses? Reads which E-Sys classes, methods and fields this jar refers to and looks each of them up in the E-Sys
 * whose Java runs this ({@code OpenLauncher.exe esys check-agent}). Prints "OK ..." or one "ERR ..." line per missing member; the exit code is the number
 * missing. This is the first thing to run for a new E-Sys version.
 */
public final class LinkCheck {
  private LinkCheck() { }

  private static final String OURS = "openlauncher/agent/";

  /** Classes named ...3 are only loaded in E-Sys 3.x, those named ...25 only in newer versions. */
  static boolean applies(String file, boolean esys3) {
    String c = file.replaceAll("^.*/|\\.class$|\\$.*", "");
    return !c.endsWith(esys3 ? "25" : "3");
  }

  private static boolean applies(String file) { return applies(file, Esys.get() instanceof Esys.V3); }

  public static void main(String[] args) throws Exception {
    URL here = LinkCheck.class.getResource("LinkCheck.class");
    TreeSet<String> refs = new TreeSet<>();
    if (here.openConnection() instanceof JarURLConnection) {
      try (JarFile jar = ((JarURLConnection) here.openConnection()).getJarFile()) {
        for (JarEntry e : Collections.list(jar.entries())) if (e.getName().startsWith(OURS) && e.getName().endsWith(".class") && applies(e.getName())) read(jar.getInputStream(e), refs);
      }
    } else {
      for (java.io.File f : new java.io.File(here.toURI()).getParentFile().listFiles()) if (f.getName().endsWith(".class") && applies(f.getName())) read(new java.io.FileInputStream(f), refs);
    }
    Esys e = Esys.get();
    if (e != null) refs.addAll(e.privateParts());
    List<String> missing = new ArrayList<>();
    for (String r : refs) if (!(r.indexOf('#') < 0 ? exists(r) : hidden(r))) missing.add(r);
    if (e == null) System.err.println("ERR no main window we know: labels may work, the tools and the FA/SVT backup won't (add a subclass of Esys)");
    for (String m : missing) System.err.println("ERR missing or not public in this E-Sys: " + m);
    System.err.println((missing.isEmpty() ? "OK" : "NOTE") + " " + (refs.size() - missing.size()) + " of " + refs.size() + " parts of E-Sys the agent uses found; windows: "
        + (e == null ? "unknown" : e.getClass().getSimpleName()) + "; Java " + System.getProperty("java.version"));
    System.exit(Math.min(100, missing.size() + (e == null ? 1 : 0)));
  }

  private static boolean foreign(String c) { return c.startsWith("com/bmw/") || c.startsWith("[Lcom/bmw/"); }

  /** collects the references in a class file's constant pool: "class", "class.method(args)result" or "class.field:type" */
  private static void read(InputStream raw, TreeSet<String> refs) throws IOException {
    try (DataInputStream in = new DataInputStream(new BufferedInputStream(raw))) {
      in.readInt();
      in.readInt();
      int n = in.readUnsignedShort();
      Object[] pool = new Object[n];
      int[] tag = new int[n];
      for (int i = 1; i < n; i++) {
        tag[i] = in.readUnsignedByte();
        switch (tag[i]) {
          case 1: pool[i] = in.readUTF(); break;
          case 3: case 4: in.readInt(); break;
          case 5: case 6: in.readLong(); i++; break;
          case 7: case 8: case 16: case 19: case 20: pool[i] = new int[] { in.readUnsignedShort() }; break;
          case 9: case 10: case 11: case 12: case 17: case 18: pool[i] = new int[] { in.readUnsignedShort(), in.readUnsignedShort() }; break;
          case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
          default: throw new IOException("constant " + tag[i]);
        }
      }
      for (int i = 1; i < n; i++) {
        if (tag[i] == 7) {
          String c = (String) pool[((int[]) pool[i])[0]];
          if (foreign(c)) refs.add(c.startsWith("[") ? c.replaceAll("^\\[+L|;$", "") : c);
        } else if (tag[i] == 9 || tag[i] == 10 || tag[i] == 11) {
          int[] r = (int[]) pool[i], nt = (int[]) pool[r[1]];
          String c = (String) pool[((int[]) pool[r[0]])[0]], name = (String) pool[nt[0]], type = (String) pool[nt[1]];
          if (foreign(c) && !c.startsWith("[")) refs.add(c + "." + name + (tag[i] == 9 ? ":" : "") + type);
        }
      }
    }
  }

  /** found, and public: our classes aren't in E-Sys's packages */
  private static boolean exists(String ref) {
    int dot = ref.indexOf('.');
    try {
      ClassLoader l = LinkCheck.class.getClassLoader();
      Class<?> c = Class.forName((dot < 0 ? ref : ref.substring(0, dot)).replace('/', '.'), false, l);
      if (!Modifier.isPublic(c.getModifiers())) return false;
      if (dot < 0) return true;
      String m = ref.substring(dot + 1);
      int p = m.indexOf('('), f = m.indexOf(':');
      if (p < 0) return field(c, m.substring(0, f), true);
      java.lang.invoke.MethodType t = java.lang.invoke.MethodType.fromMethodDescriptorString(m.substring(p), l);
      String name = m.substring(0, p);
      if (name.equals("<init>")) return Modifier.isPublic(c.getDeclaredConstructor(t.parameterArray()).getModifiers());
      return method(c, name, t);
    } catch (ReflectiveOperationException | LinkageError | TypeNotPresentException e) {
      return false;
    }
  }

  /** a private field or method, "class#name" */
  private static boolean hidden(String ref) {
    int h = ref.indexOf('#');
    Class<?> c = Esys.find(ref.substring(0, h));
    if (c == null) return false;
    if (field(c, ref.substring(h + 1), false)) return true;
    try {
      for (; c != null; c = c.getSuperclass()) for (java.lang.reflect.Method m : c.getDeclaredMethods()) if (m.getName().equals(ref.substring(h + 1))) return true;
    } catch (LinkageError e) {
      return false;
    }
    return false;
  }

  private static boolean field(Class<?> c, String name, boolean open) {
    for (; c != null; c = c.getSuperclass()) {
      try {
        return !open || Modifier.isPublic(c.getDeclaredField(name).getModifiers());
      } catch (NoSuchFieldException e) {
        // in a superclass
      }
    }
    return false;
  }

  private static boolean method(Class<?> c, String name, java.lang.invoke.MethodType t) {
    for (Class<?> k = c; k != null; k = k.getSuperclass())
      for (java.lang.reflect.Method m : k.getDeclaredMethods())
        if (m.getName().equals(name) && m.getReturnType() == t.returnType() && java.util.Arrays.equals(m.getParameterTypes(), t.parameterArray()))
          return Modifier.isPublic(m.getModifiers());
    for (Class<?> k = c; k != null; k = k.getSuperclass()) for (Class<?> i : k.getInterfaces()) if (method(i, name, t)) return true;
    return c.isInterface() && method(Object.class, name, t);
  }
}
