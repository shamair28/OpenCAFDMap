package openlauncher.agent;

import com.bmw.esys.domain.AbstractLogicCommon;
import java.io.OutputStream;
import java.util.List;
import javax.xml.transform.Source;

/**
 * A list of vehicle orders (FA) as E-Sys has it in memory: {@link Orders25} for E-Sys 25.x and 26.x, {@link Orders3} for 3.x (see {@link Caf}). E-Sys
 * keeps the open one in a logic object (FalLogic).
 */
interface Orders {
  /** E-Sys's own object */
  Object model();

  List<Order> orders();

  void write(OutputStream out, boolean formatted) throws Exception;

  /** a copy that shares nothing with this one */
  Orders copy() throws Exception;

  /** One vehicle order. Two of them are equal when they stand for the same object of E-Sys. */
  abstract class Order {
    abstract Object model();

    /** the 17 characters; null: unknown */
    abstract String vin();

    /** main series; null: unknown */
    abstract String series();

    abstract FaTables.Order read();

    /** writes an edited order into this one */
    abstract void write(FaTables.Order o) throws Exception;

    @Override public final boolean equals(Object o) { return o instanceof Order && ((Order) o).model() == model(); }

    @Override public final int hashCode() { return System.identityHashCode(model()); }
  }

  abstract class Kind {
    /** null: not a list of vehicle orders */
    abstract Orders of(Object o);

    abstract Orders read(Source in) throws Exception;

    /** the order that's active in an open list; null: none */
    abstract Order active(AbstractLogicCommon logic);

    abstract void activate(AbstractLogicCommon logic, Order o);

    /** the open list as E-Sys itself writes it */
    abstract String xml(AbstractLogicCommon logic) throws Exception;
  }

  Kind KIND = Esys.exists("com.bmw.esys.domain.jaxb.fal.TFaList") ? new Orders25.Kind25() : new Orders3.Kind3();

  static Orders of(Object o) { return o == null ? null : KIND.of(o); }
}
