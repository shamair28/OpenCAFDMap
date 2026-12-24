package openlauncher.agent;

import com.bmw.esys.domain.jaxb.caf1.Caf1;
import com.bmw.esys.domain.jaxb.caf1.TData;
import com.bmw.esys.domain.jaxb.caf1.TDatagroup;
import com.bmw.esys.domain.jaxb.caf1.TFunction;
import com.bmw.esys.domain.jaxb.caf1.TInterpretations;
import com.bmw.esys.domain.jaxb.caf1.TParamCluster;
import com.bmw.esys.domain.jaxb.caf1.TSWEHeader;
import com.bmw.esys.domain.jaxb.caf1.TSWEIdent;
import com.bmw.esys.domain.jaxb.caf1.TStorageInfo;
import com.bmw.esys.domain.jaxb.caf1.TValue;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.xml.namespace.QName;

/** CAFDs of E-Sys 25.x and 26.x */
final class Caf25 implements Caf {
  static final Jaxb<Caf1> XML = Jaxb.typed(Caf1.class, new QName("http://bmw.com/2005/psdz.data.caf", "caf"));

  private final Caf1 caf;

  Caf25(Caf1 caf) { this.caf = caf; }

  @Override public Object model() { return caf; }

  @Override public Labeller.Id id() {
    TSWEHeader h = caf.getSweHeader();
    TSWEIdent i = h == null ? null : h.getCafIdent();
    return i == null ? Labeller.Id.NONE : Labeller.Id.of(i.getId(), i.getMainVersion(), i.getSubVersion(), i.getPatchVersion());
  }

  @Override public String ecu() { return caf.getSweHeader() == null ? null : caf.getSweHeader().getEcuName(); }

  @Override public void ecu(String name) { if (caf.getSweHeader() != null) caf.getSweHeader().setEcuName(name); }

  @Override public List<GroupOf> groups() {
    List<GroupOf> l = new ArrayList<>();
    if (caf.getData() != null && caf.getData().getDatagroup() != null) for (TDatagroup g : caf.getData().getDatagroup()) l.add(new GroupOf(g));
    return l;
  }

  @Override public void write(OutputStream out) throws Exception { XML.write(caf, out, false); }

  static final class GroupOf implements Group {
    private final TDatagroup g;

    GroupOf(TDatagroup g) { this.g = g; }

    @Override public String name() { return g.getName(); }

    @Override public void name(String n) { g.setName(n); }

    @Override public String address() { return g.getAddress(); }

    @Override public String kind() { return g.getDatagroupClass(); }

    @Override public List<FunctionOf> functions() {
      if (g.getFunction() == null) return Collections.emptyList();
      List<FunctionOf> l = new ArrayList<>(g.getFunction().size());
      for (TFunction f : g.getFunction()) l.add(new FunctionOf(f));
      return l;
    }
  }

  static final class FunctionOf implements Function {
    private final TFunction f;
    private String mask;

    FunctionOf(TFunction f) { this.f = f; }

    @Override public String name() { return f.getName(); }

    @Override public void name(String n) { f.setName(n); }

    @Override public String comment() { return f.getComment(); }

    @Override public void comment(String c) { f.setComment(c); }

    @Override public int start() {
      TStorageInfo s = f.getStorageInfo();
      return s == null || s.getStart() == null ? 0 : s.getStart().intValue();
    }

    @Override public int end() {
      TStorageInfo s = f.getStorageInfo();
      return s == null || s.getEnd() == null ? start() : s.getEnd().intValue();
    }

    @Override public String mask() {
      if (mask != null) return mask;
      TStorageInfo s = f.getStorageInfo();
      return mask = Labeller.mask(s == null || s.getMask() == null ? null : s.getMask().getValue());
    }

    @Override public List<ValueOf> values() {
      if (f.getCondParam() == null) return Collections.emptyList();
      List<ValueOf> l = new ArrayList<>(f.getCondParam().size());
      for (TParamCluster p : f.getCondParam()) l.add(new ValueOf(p));
      return l;
    }

    @Override public Value read() { return f.getInterpretation() == null ? null : new ReadOf(f.getInterpretation()); }
  }

  static final class ValueOf implements Value {
    private final TParamCluster p;

    ValueOf(TParamCluster p) { this.p = p; }

    @Override public String name() { return p.getParamName(); }

    @Override public void name(String n) { p.setParamName(n); }

    @Override public String code() { return hex(p.getValues()); }
  }

  static final class ReadOf implements Value {
    private final TInterpretations i;

    ReadOf(TInterpretations i) { this.i = i; }

    @Override public String name() { return i.getParamName(); }

    @Override public void name(String n) { i.setParamName(n); }

    @Override public String code() { return hex(i.getValues()); }
  }

  static String hex(TValue v) {
    if (v == null || v.getUnitVal() == null || v.getUnitVal().isEmpty()) return "";
    List<TValue.UnitVal> u = v.getUnitVal();
    if (u.size() == 1) return u.get(0) == null ? "" : Text.hex(u.get(0).getValue());
    StringBuilder sb = new StringBuilder();
    for (TValue.UnitVal x : u) if (x != null) sb.append(Text.hex(x.getValue()));
    return sb.toString();
  }

  static final class Model25 extends Model {
    @Override Caf caf(Object o) { return o instanceof Caf1 ? new Caf25((Caf1) o) : null; }

    @Override boolean isData(Object o) { return o instanceof TData; }

    @Override Group group(Object o) { return o instanceof TDatagroup ? new GroupOf((TDatagroup) o) : null; }

    @Override Function function(Object o) { return o instanceof TFunction ? new FunctionOf((TFunction) o) : null; }

    @Override boolean isRead(Object o) { return o instanceof TInterpretations; }

    @Override boolean isValue(Object o) { return o instanceof TParamCluster; }

    @Override String code(Object v) { return v instanceof TValue ? hex((TValue) v) : null; }
  }
}
