// Live test of FA Helper Apply in a real E-Sys window (tests/live_apply.py with an FA .xml): E-Sys is started exactly
// like OpenLauncher starts it, but with this script in place of bootstrap.js. It opens the FA in E-Sys's FA editor,
// then uses the FA Helper's own window: read E-Sys's FA, tick one option, press Apply. Then it checks that E-Sys's
// document has the option, and nothing else changed. Results go to -Docm.test.out; E-Sys is closed without saving.
var System = java.lang.System, File = java.io.File, SwingUtilities = javax.swing.SwingUtilities;
var FA = String(System.getProperty("ocm.test.file")), OUT = String(System.getProperty("ocm.test.out"));
var lines = [];
function say(s) {
  lines.push(String(s));
  try {
    var w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(OUT), "UTF-8");
    w.write(lines.join("\r\n") + "\r\n");
    w.close();
  } catch (e) {}
}
function onEdt(fn) {
  var box = { v: null, e: null };
  SwingUtilities.invokeAndWait(function () { try { box.v = fn(); } catch (e) { box.e = e; } });
  if (box.e) throw box.e;
  return box.v;
}
function waitFor(what, seconds, fn) {
  for (var i = 0; i < seconds * 2; i++) {
    var v = null;
    try { v = fn(); } catch (e) {}
    if (v) return v;
    java.lang.Thread.sleep(500);
  }
  throw "timed out waiting for " + what;
}
function controllerClass() {
  var names = ["com.bmw.esys.gui.control.guicontroller.EsysGUIController", "com.bmw.esys.gui.control.EsysController"];
  for (var i = 0; i < names.length; i++) { try { return java.lang.Class.forName(names[i]); } catch (e) {} }
  return null;
}
function all(root, cls, out) {
  out = out || [];
  if (cls.isInstance(root)) out.push(root);
  if (root instanceof java.awt.Container) {
    var cs = root.getComponents();
    for (var i = 0; i < cs.length; i++) all(cs[i], cls, out);
  }
  return out;
}

var worker = new java.lang.Thread(function () {
  var code = 1;
  try {
    say("E-Sys " + System.getProperty("ocm.esysVersion") + ", Java " + System.getProperty("java.version"));
    var tools = waitFor("OpenLauncher's tools", 240, function () { return System.getProperties().get("ocm.toolsObj"); });
    var helper = waitFor("the FA Helper", 60, function () { return tools.fa(); });
    var CC = controllerClass(), C = Java.type(CC.getName());
    var inst = waitFor("E-Sys's controller", 120, function () {
      var f = CC.getDeclaredField("instance"); f.setAccessible(true); return f.get(null);
    });
    waitFor("E-Sys's window", 120, function () { var fr = inst.getEsysFrame(); return fr && fr.isShowing() ? fr : null; });

    var params = new java.util.HashMap();
    params.put("file", new File(FA));
    onEdt(function () { C.openModule("FAFPEditor", "module.section.editors", params); });
    var logic = waitFor("the FA in the FA editor", 60, function () {
      return onEdt(function () {
        var ls = helper._.faLogics().filter(function (l) { return !!l.getModel(); });
        return ls.length ? ls[0] : null;
      });
    });
    var before = onEdt(function () { return helper._.stateOf(logic.getModel().getId().get(0)); });
    say("FA editor shows " + before.series + " " + before.tk + ", " + Object.keys(before.sa).length + " options");

    var panel = onEdt(function () { return helper.build(); });
    var JButton = java.lang.Class.forName("javax.swing.JButton"), JTable = java.lang.Class.forName("javax.swing.JTable");
    function button(re) {
      var b = all(panel, JButton).filter(function (x) { return re.test(String(x.getText())); })[0];
      if (!b) throw "no button " + re + " in " + all(panel, JButton).map(function (x) { return String(x.getText()); }).join(" | ");
      return b;
    }
    onEdt(function () { button(/read.*fa|e-sys.*fa|from e-sys/i).doClick(); });
    var tick = onEdt(function () {                       // the first option the FA doesn't have yet
      var t = all(panel, JTable)[0], m = t.getModel();
      for (var r = 0; r < m.getRowCount(); r++) {
        var c = String(m.getValueAt(r, 1));
        if (!before.sa[c]) { m.setValueAt(java.lang.Boolean.TRUE, r, 0); return c; }
      }
      return null;
    });
    if (!tick) throw "no option to tick";
    var apply = onEdt(function () { return button(/^Apply/); });
    if (!onEdt(function () { return apply.isEnabled(); })) throw "Apply is not enabled after ticking " + tick;
    onEdt(function () { apply.doClick(); });
    var after = onEdt(function () { return helper._.stateOf(logic.getModel().getId().get(0)); });
    var gone = Object.keys(before.sa).filter(function (c) { return !after.sa[c]; });
    var added = Object.keys(after.sa).filter(function (c) { return !before.sa[c]; });
    var same = ["series", "tk", "tc"].every(function (k) { return before[k] === after[k]; }) &&
               ["ho", "e"].every(function (k) { return Object.keys(before[k]).sort().join() === Object.keys(after[k]).sort().join(); });
    var ok = added.length === 1 && added[0] === tick && !gone.length && same;
    say((ok ? "PASS" : "FAIL") + " FA Helper Apply: ticked " + tick + "; E-Sys's FA gained [" + added + "], lost [" + gone +
        "], everything else " + (same ? "unchanged" : "CHANGED"));
    code = ok ? 0 : 1;
  } catch (e) {
    say("ERROR " + e);
  }
  say("DONE " + (code === 0 ? "PASS" : "FAIL"));
  java.lang.Runtime.getRuntime().halt(code);   // no save prompt: nothing was written
}, "ocm-test-fa-apply");
worker.start();

load(new File(new File(__DIR__), "bootstrap.js").getPath());
