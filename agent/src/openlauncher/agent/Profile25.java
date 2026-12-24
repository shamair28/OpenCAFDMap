package openlauncher.agent;

import com.bmw.esys.domain.jaxb.fp.TCategory;
import com.bmw.esys.domain.jaxb.fp.TFzgProfil;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** vehicle profiles of E-Sys 25.x and 26.x */
final class Profile25 implements Profile {
  private final TFzgProfil fp;

  Profile25(TFzgProfil fp) { this.fp = fp; }

  @Override public Object model() { return fp; }

  @Override public String mainSeries() { return fp.getHeader() == null ? null : fp.getHeader().getMainSeries(); }

  @Override public List<CategoryOf> categories() {
    List<CategoryOf> l = new ArrayList<>();
    if (fp.getStandardFP() != null && fp.getStandardFP().getCat() != null) for (TCategory c : fp.getStandardFP().getCat()) l.add(new CategoryOf(c));
    return l;
  }

  static final class CategoryOf implements Entry {
    private final TCategory c;

    CategoryOf(TCategory c) { this.c = c; }

    @Override public int value() { return c.getVal(); }

    @Override public void name(String n) { c.setName(n); c.setNameEN(n); }

    @Override public List<CriterionOf> criteria() {
      List<CriterionOf> l = new ArrayList<>();
      if (c.getCrit() != null) for (TCategory.Crit k : c.getCrit()) l.add(new CriterionOf(k));
      return l;
    }
  }

  static final class CriterionOf implements Entry {
    private final TCategory.Crit k;

    CriterionOf(TCategory.Crit k) { this.k = k; }

    @Override public int value() { return k.getVal(); }

    @Override public void name(String n) { k.setName(n); k.setNameEN(n); }

    @Override public List<Entry> criteria() { return Collections.emptyList(); }
  }

  static final class Kind25 extends Kind {
    @Override Profile of(Object o) { return o instanceof TFzgProfil ? new Profile25((TFzgProfil) o) : null; }
  }
}
