package openlauncher.agent;

import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import javax.xml.namespace.QName;
import javax.xml.transform.Source;

/**
 * Reads and writes E-Sys's model objects with the JAXB they were made for: javax.xml.bind up to E-Sys 25.x, jakarta.xml.bind from 26.04 on (the wrong
 * one reads and writes them empty). Neither is part of Java, so it's all looked up in E-Sys.
 */
final class Jaxb<T> {
  private final Class<T> type;
  private final QName root;
  private final String api;
  private Object context;

  Jaxb(Class<T> type, QName root) {
    this.type = type;
    this.root = root;
    String p = "javax.xml.bind.";
    for (Annotation a : type.getAnnotations()) if (a.annotationType().getName().startsWith("jakarta.")) p = "jakarta.xml.bind.";
    api = p;
  }

  private Class<?> api(String name) throws ClassNotFoundException { return Class.forName(api + name); }

  private synchronized Object context() throws ReflectiveOperationException {
    if (context == null) context = api("JAXBContext").getMethod("newInstance", Class[].class).invoke(null, (Object) new Class<?>[] { type });
    return context;
  }

  void write(T value, OutputStream out, boolean formatted) throws Exception {
    Object element = api("JAXBElement").getConstructor(QName.class, Class.class, Object.class).newInstance(root, type, value);
    Object m = api("JAXBContext").getMethod("createMarshaller").invoke(context());
    Class<?> marshaller = api("Marshaller");
    if (formatted) marshaller.getMethod("setProperty", String.class, Object.class).invoke(m, "jaxb.formatted.output", Boolean.TRUE);
    call(marshaller.getMethod("marshal", Object.class, OutputStream.class), m, element, out);
  }

  T read(Source in) throws Exception {
    Object u = api("JAXBContext").getMethod("createUnmarshaller").invoke(context());
    Object element = call(api("Unmarshaller").getMethod("unmarshal", Source.class, Class.class), u, in, type);
    return type.cast(api("JAXBElement").getMethod("getValue").invoke(element));
  }

  /** a copy that shares nothing with the original */
  T copy(T value) throws Exception {
    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
    write(value, b, false);
    return read(new javax.xml.transform.stream.StreamSource(new java.io.ByteArrayInputStream(b.toByteArray())));
  }

  private static Object call(Method m, Object on, Object... args) throws Exception {
    try {
      return m.invoke(on, args);
    } catch (java.lang.reflect.InvocationTargetException e) {
      throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
    }
  }
}
