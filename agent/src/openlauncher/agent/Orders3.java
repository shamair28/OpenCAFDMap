package openlauncher.agent;

import com.bmw.esys.domain.AbstractLogicCommon;
import com.bmw.esys.domain.base.fal.ObjectFactory;
import com.bmw.esys.domain.base.fal.TFaList;
import com.bmw.esys.domain.base.fal.TStandardFA;
import com.bmw.esys.domain.da.DataAccessUtils;
import com.bmw.esys.domain.fa.FalLogic;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.xml.transform.Source;

/** vehicle orders of E-Sys 3.x (JAXB 1 classes: interfaces, made by their ObjectFactory, with lists that have no types) */
final class Orders3 implements Orders {
  private static final Jaxb<TFaList> XML = Jaxb.old(TFaList.class);

  private final TFaList list;

  Orders3(TFaList list) { this.list = list; }

  @Override public Object model() { return list; }

  @Override public List<Order> orders() {
    List<Order> l = new ArrayList<>();
    for (Object i : list.getId()) l.add(new OrderOf((TFaList.Id) i));
    return l;
  }

  @Override public void write(OutputStream out, boolean formatted) throws Exception { XML.write(list, out, formatted); }

  @Override public Orders copy() throws Exception { return new Orders3(XML.copy(list)); }

  static final class OrderOf extends Order {
    private final TFaList.Id id;

    OrderOf(TFaList.Id id) { this.id = id; }

    @Override Object model() { return id; }

    private TStandardFA fa() { return id.getFa() == null ? null : id.getFa().getStandardFA(); }

    @Override String vin() { return id.getFa() == null || id.getFa().getHeader() == null ? null : id.getFa().getHeader().getVinLong(); }

    @Override String series() { return fa() == null ? null : fa().getSeries(); }

    @Override FaTables.Order read() {
      TStandardFA f = fa();
      return f == null ? new FaTables.Order() : FaTables.Order.of(f.getSeries(), f.getTypeKey(), f.getTimeCriteria(), f.getSaCodes() == null ? null : f.getSaCodes().getSaCode(),
          f.getHoCodes() == null ? null : f.getHoCodes().getHoCode(), f.getECodes() == null ? null : f.getECodes().getECode());
    }

    @Override void write(FaTables.Order o) throws Exception {
      TStandardFA f = fa();
      f.setTypeKey(o.typeKey);
      if (!o.timeCriteria.isEmpty()) f.setTimeCriteria(o.timeCriteria);
      ObjectFactory make = new ObjectFactory();
      if (f.getSaCodes() == null) f.setSaCodes(make.createTStandardFASaCodesType());
      if (f.getHoCodes() == null) f.setHoCodes(make.createTStandardFAHoCodesType());
      if (f.getECodes() == null) f.setECodes(make.createTStandardFAECodesType());
      put(f.getSaCodes().getSaCode(), o.sa);
      put(f.getHoCodes().getHoCode(), o.ho);
      put(f.getECodes().getECode(), o.e);
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void put(List list, Collection<String> codes) {
      list.clear();
      list.addAll(codes);
    }
  }

  static final class Kind3 extends Kind {
    @Override Orders of(Object o) { return o instanceof TFaList ? new Orders3((TFaList) o) : null; }

    @Override Orders read(Source in) throws Exception { return new Orders3(XML.read(in)); }

    @Override Order active(AbstractLogicCommon logic) {
      Object i = Esys.call(logic, "getActivatedFa");                    // the same method as in newer versions, with another result type
      return i == null ? null : new OrderOf((TFaList.Id) i);
    }

    @Override void activate(AbstractLogicCommon logic, Order o) { ((FalLogic) logic).activate((TFaList.Id) o.model()); }

    @Override String xml(AbstractLogicCommon logic) throws Exception { return DataAccessUtils.write(logic.getModel(), false); }
  }
}
