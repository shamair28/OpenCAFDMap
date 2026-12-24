package openlauncher.agent;

import java.util.List;

/** A vehicle profile (FP) as E-Sys has it in memory: {@link Profile25} for E-Sys 25.x and 26.x, {@link Profile3} for 3.x (see {@link Caf}). */
interface Profile {
  Object model();

  /** may be null */
  String mainSeries();

  List<? extends Entry> categories();

  /** a category, or one of its criteria */
  interface Entry {
    int value();

    void name(String n);

    List<? extends Entry> criteria();
  }

  /** null: not a vehicle profile */
  static Profile of(Object o) {
    return o == null || Kind.IT == null ? null : Kind.IT.of(o);
  }

  abstract class Kind {
    abstract Profile of(Object o);

    static final Kind IT = Esys.exists("com.bmw.esys.domain.jaxb.fp.TFzgProfil") ? new Profile25.Kind25() : Esys.exists("com.bmw.esys.domain.base.fp.TFzgProfil") ? new Profile3.Kind3() : null;
  }
}
