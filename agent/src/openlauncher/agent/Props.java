package openlauncher.agent;

import java.io.File;

/** What OpenLauncher passed along ({@code -Docm.*}, see crates/ocm-core/src/esys.rs launch_command). */
final class Props {
  private Props() { }

  /** The property, or null when it isn't set or empty. */
  static String get(String name) {
    String v = System.getProperty("ocm." + name);
    return v == null || v.isEmpty() ? null : v;
  }

  static String get(String name, String def) {
    String v = get(name);
    return v == null ? def : v;
  }

  static File dir(String name) {
    String v = get(name);
    return v == null ? null : new File(v);
  }

  /** Launch options (OpenLauncher > Launch options): {@code -Docm.feature.<name>=0} switches a feature off. */
  static boolean feature(String name) {
    return !"0".equals(System.getProperty("ocm.feature." + name, "1"));
  }

  static final String ESYS_VERSION = get("esysVersion", "");

  /** Was OpenLauncher tested with this E-Sys version? Tools that edit E-Sys's documents ask this first. */
  static boolean testedEsys() {
    for (String p : get("testedEsys", "25.,26.").split(",")) if (!p.isEmpty() && ESYS_VERSION.startsWith(p)) return true;
    return false;
  }

  /** The soft gate for Apply: a tested E-Sys version, or "Try anyway" in OpenLauncher. */
  static boolean applyAllowed() {
    return testedEsys() || "1".equals(get("tryUntested"));
  }

  static String versionText() {
    return ESYS_VERSION.isEmpty() ? "(unknown version)" : ESYS_VERSION;
  }

  private static final boolean CHINESE = "zh-CN".equals(get("ui"));

  /** Interface text in OpenLauncher's language. */
  static String tr(String english, String chinese) {
    return CHINESE ? chinese : english;
  }
}
