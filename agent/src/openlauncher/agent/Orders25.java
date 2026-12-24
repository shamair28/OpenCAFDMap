package openlauncher.agent;

import com.bmw.esys.domain.AbstractLogicCommon;
import com.bmw.esys.domain.AbstractLogicJaxb2;
import com.bmw.esys.domain.fa.FalLogic;
import com.bmw.esys.domain.jaxb.fal.TFaList;
import com.bmw.esys.domain.jaxb.fal.TStandardFA;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.xml.namespace.QName;
import javax.xml.transform.Source;

/** vehicle orders of E-Sys 25.x and 26.x */
final class Orders25 implements Orders {
  private static final Jaxb<TFaList> XML = Jaxb.typed(TFaList.class, new QName("", "faList"));

  private final TFaList list;

  Orders25(TFaList list) { this.list = list; }

  @Override public Object model() { return list; }

  @Override public List<Order> orders() {
    List<Order> l = new ArrayList<>();
    for (TFaList.Id i : list.getId()) l.add(new OrderOf(i));
    return l;
  }

  @Override public void write(OutputStream out, boolean formatted) throws Exception { XML.write(list, out, formatted); }

  @Override public Orders copy() throws Exception { return new Orders25(XML.copy(list)); }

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

    @Override void write(FaTables.Order o) {
      TStandardFA f = fa();
      f.setTypeKey(o.typeKey);
      if (!o.timeCriteria.isEmpty()) f.setTimeCriteria(o.timeCriteria);
      if (f.getSaCodes() == null) f.setSaCodes(new TStandardFA.SaCodes());
      if (f.getHoCodes() == null) f.setHoCodes(new TStandardFA.HoCodes());
      if (f.getECodes() == null) f.setECodes(new TStandardFA.ECodes());
      put(f.getSaCodes().getSaCode(), o.sa);
      put(f.getHoCodes().getHoCode(), o.ho);
      put(f.getECodes().getECode(), o.e);
    }

    private static void put(List<String> list, Collection<String> codes) {
      list.clear();
      list.addAll(codes);
    }
  }

  static final class Kind25 extends Kind {
    @Override Orders of(Object o) { return o instanceof TFaList ? new Orders25((TFaList) o) : null; }

    @Override Orders read(Source in) throws Exception { return new Orders25(XML.read(in)); }

    @Override Order active(AbstractLogicCommon logic) {
      TFaList.Id i = ((FalLogic) logic).getActivatedFa();
      return i == null ? null : new OrderOf(i);
    }

    @Override void activate(AbstractLogicCommon logic, Order o) { ((FalLogic) logic).activate((TFaList.Id) o.model()); }

    @Override String xml(AbstractLogicCommon logic) throws Exception { return ((AbstractLogicJaxb2) logic).marshal(); }
  }
}
