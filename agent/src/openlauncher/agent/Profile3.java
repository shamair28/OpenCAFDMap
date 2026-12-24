package openlauncher.agent;

import com.bmw.esys.domain.base.fp.TCategory;
import com.bmw.esys.domain.base.fp.TFzgProfil;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** vehicle profiles of E-Sys 3.x (JAXB 1 classes) */
final class Profile3 implements Profile {
  private final TFzgProfil fp;

  Profile3(TFzgProfil fp) { this.fp = fp; }

  @Override public Object model() { return fp; }

  @Override public String mainSeries() { return fp.getHeader() == null ? null : fp.getHeader().getMainSeries(); }

  @Override public List<CategoryOf> categories() {
    List<CategoryOf> l = new ArrayList<>();
    if (fp.getStandardFP() != null && fp.getStandardFP().getCat() != null) for (Object c : fp.getStandardFP().getCat()) l.add(new CategoryOf((TCategory) c));
    return l;
  }

  static final class CategoryOf implements Entry {
    private final TCategory c;

    CategoryOf(TCategory c) { this.c = c; }

    @Override public int value() { return c.getVal(); }

    @Override public void name(String n) { c.setName(n); c.setNameEN(n); }

    @Override public List<CriterionOf> criteria() {
      List<CriterionOf> l = new ArrayList<>();
      if (c.getCrit() != null) for (Object k : c.getCrit()) l.add(new CriterionOf((TCategory.CritType) k));
      return l;
    }
  }

  static final class CriterionOf implements Entry {
    private final TCategory.CritType k;

    CriterionOf(TCategory.CritType k) { this.k = k; }

    @Override public int value() { return k.getVal(); }

    @Override public void name(String n) { k.setName(n); k.setNameEN(n); }

    @Override public List<Entry> criteria() { return Collections.emptyList(); }
  }

  static final class Kind3 extends Kind {
    @Override Profile of(Object o) { return o instanceof TFzgProfil ? new Profile3((TFzgProfil) o) : null; }
  }
}
