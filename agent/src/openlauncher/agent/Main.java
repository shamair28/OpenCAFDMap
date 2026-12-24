package openlauncher.agent;

import com.bmw.esys.commons.PropertyManager;
import java.awt.Frame;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Entry point for an E-Sys started by OpenLauncher (crates/ocm-core/src/esys.rs launch_command): sets up the agent, then starts E-Sys exactly as
 * E-Sys.bat does. OpenLauncher runs E-Sys's own Java with E-Sys's classpath and this jar in front of it. Nothing is installed into E-Sys and none of its
 * classes are changed; an E-Sys started any other way never runs this code.
 */
public final class Main {
  private Main() { }

  public static void main(String[] args) {
    if (!"1".equals(System.getProperty("ocm.launcher"))) {
      System.err.println("OpenLauncher's agent must be started by OpenLauncher.");
      System.exit(2);
    }
    // the agent is optional for E-Sys: any problem is logged and E-Sys starts without it
    try {
      start();
    } catch (Throwable e) {
      Log.log("The agent failed to load, starting E-Sys without labels: " + e);
      e.printStackTrace();
    }
    try {
      language();
    } catch (Throwable e) {
      Log.log("E-Sys language: couldn't be set, E-Sys uses its own setting: " + e);
    }

    // E-Sys's main class comes from its own E-Sys.bat. If E-Sys fails while starting, log why and exit: otherwise Java's GUI thread keeps the process
    // alive and the splash screen stays up forever.
    String main = Props.get("main", "com.bmw.esys.gui.control.Framework");
    try {
      Class.forName(main).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
    } catch (Throwable e) {
      String msg = "E-Sys " + Props.ESYS_VERSION + " failed to start (" + main + "): " + Log.why(e);
      System.err.println(msg);
      e.printStackTrace();
      Log.log(msg);
      Log.flush();
      System.exit(3);
    }
  }

  private static void start() {
    List<String> off = new ArrayList<>();
    for (String f : new String[] { "labels", "tools", "backup" }) if (!Props.feature(f)) off.add(f);
    if (!off.isEmpty()) Log.log("Launch options: off for this session: " + String.join(", ", off));

    File exe = Props.dir("exe"), runtime = Props.dir("runtime");
    Names names = new Names(Props.dir("defs"), Props.dir("contrib"), Props.get("series", "G020"),
        exe == null || runtime == null ? null : new OnDemand(exe, runtime));
    Esys esys = Esys.get();
    boolean tools = Props.feature("tools"), backup = Props.feature("backup");
    if (tools && !Esys.exists("com.bmw.esys.gui.outlookbar.OutlookBarPanel")) { tools = false; Log.log("OpenLauncher section: this E-Sys has no outlook bar, tools not added"); }
    if ((tools || backup) && esys == null) { tools = backup = false; Log.log("Tools and FA/SVT backup off: OpenLauncher doesn't know this E-Sys's windows"); }

    TreeWatch trees = new TreeWatch(names, Props.feature("labels"));
    trees.start();
    if (tools) part("OpenLauncher tools", () -> new Tools(esys, names, trees).start());
    File home = Props.dir("datadir");
    if (backup && home == null) Log.log("FA/SVT backup off: E-Sys data folder (Path.Home) unknown");
    else if (backup) part("FA/SVT backup", () -> new Backup(esys, home).start());
    Log.log("OpenLauncher agent started (Java " + System.getProperty("java.version") + ", E-Sys " + Props.versionText() + ")");
  }

  /** Every part is optional: a problem only switches that part off. */
  private static void part(String what, Runnable start) {
    try { start.run(); } catch (Throwable e) { Log.log(what + " not loaded: " + e); }
  }

  /**
   * OpenLauncher > Settings > E-Sys language (en or de). E-Sys picks its language once while it starts, from language= in config\Esys.properties. It's
   * set in E-Sys's settings in memory for that start-up, and E-Sys's own value goes back once its window is up, so E-Sys's Options dialog shows (and
   * saves) what's in the file. Esys.properties is never written.
   */
  private static void language() {
    String lang = Props.get("esysLanguage", "");
    if (!lang.equals("en") && !lang.equals("de")) return;
    String own = PropertyManager.getProperty("language");
    PropertyManager.setProperty("language", lang);
    Log.log("E-Sys language for this start: " + lang + " (Esys.properties has " + (Text.blank(own) ? "none" : own) + ")");
    Ui.background("Language", () -> {
      for (int i = 0; i < 600; i++) {                          // up to 5 minutes
        Thread.sleep(500);
        if (!windowUp()) continue;
        // straight into E-Sys's settings, without a change event (nothing should react to it)
        Object props = Esys.get(null, PropertyManager.class, "esysPropertiesApp");
        if (!(props instanceof Properties)) throw new IllegalStateException("E-Sys's settings not found");
        if (Text.blank(own)) ((Properties) props).remove("language"); else ((Properties) props).setProperty("language", own);
        Log.log("E-Sys language: E-Sys's window is up in " + Locale.getDefault().getLanguage() + ", its own setting is back in memory ("
            + PropertyManager.getProperty("language") + ")");
        return;
      }
    });
  }

  private static boolean windowUp() {
    for (Frame f : Frame.getFrames()) if (f.isShowing() && String.valueOf(f.getTitle()).startsWith("E-Sys")) return true;
    return false;
  }
}
