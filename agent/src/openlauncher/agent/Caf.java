package openlauncher.agent;

import java.io.OutputStream;
import java.util.List;

/**
 * A CAFD as E-Sys has it in memory. E-Sys 25.x and 26.x keep it in {@code com.bmw.esys.domain.jaxb.caf1} ({@link Caf25}), E-Sys 3.x in
 * {@code com.bmw.esys.domain.base.caf} ({@link Caf3}). Both hold the same things under the same names, but share no type, so the labeller and the tools
 * work with these interfaces. The objects are thin views: a name put here is on E-Sys's own object at once.
 */
interface Caf {
  /** E-Sys's own object */
  Object model();

  Labeller.Id id();

  /** null: the CAFD has no header */
  String ecu();

  void ecu(String name);

  List<? extends Group> groups();

  /** as the XML the definition build reads (the same as a decrypted CAFD) */
  void write(OutputStream out) throws Exception;

  interface Named {
    String name();

    void name(String n);
  }

  interface Group extends Named {
    String address();

    /** BMW's class for structural groups (SYSTEM), or null */
    String kind();

    List<? extends Function> functions();
  }

  interface Function extends Named {
    String comment();

    void comment(String c);

    int start();

    int end();

    /** as "01100000b" */
    String mask();

    /** every value the CAFD lists for this function */
    List<? extends Value> values();

    /** the value the open NCD has; null: none */
    Value read();
  }

  interface Value extends Named {
    /** the bytes as hex, "" if there are none */
    String code();
  }

  // ---------------------------------------------------------------- E-Sys's objects

  /** Tells what an object of E-Sys is (its trees hold them), for the classes this E-Sys has. */
  abstract class Model {
    /** null: not a CAFD */
    abstract Caf caf(Object o);

    abstract boolean isData(Object o);

    abstract Group group(Object o);

    abstract Function function(Object o);

    /** the value of the open NCD ("Ausgelesen") */
    abstract boolean isRead(Object o);

    /** one of the values the CAFD lists */
    abstract boolean isValue(Object o);

    /** the bytes of a parsed value as hex; null: not a value */
    abstract String code(Object value);
  }

  /** an E-Sys that keeps its CAFDs in classes we don't know: nothing is one */
  final class Unknown extends Model {
    @Override Caf caf(Object o) { return null; }

    @Override boolean isData(Object o) { return false; }

    @Override Group group(Object o) { return null; }

    @Override Function function(Object o) { return null; }

    @Override boolean isRead(Object o) { return false; }

    @Override boolean isValue(Object o) { return false; }

    @Override String code(Object value) { return null; }
  }

  Model MODEL = Esys.exists("com.bmw.esys.domain.jaxb.caf1.Caf1") ? new Caf25.Model25() : Esys.exists("com.bmw.esys.domain.base.caf.TCAF") ? new Caf3.Model3() : new Unknown();
}
