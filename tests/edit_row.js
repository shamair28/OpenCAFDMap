// Run by test_edit_row.py: E-Sys's editor for a value, rebuilt the way ValidatingTreeCellEditor.getCheckBox makes it (a row
// of 400x16 pixels, the drop-down list as wide as its longest entry), in a tree agent.js watches. No E-Sys, no window.
// arguments: the esys folder, a log file
var System = java.lang.System, SwingUtilities = javax.swing.SwingUtilities, Rectangle = java.awt.Rectangle, Dimension = java.awt.Dimension;
var props = { launcher: "1", defs: ".", agent: arguments[0] + "/agent.js", log: arguments[1], "feature.tools": "0", "feature.backup": "0" };
for (var k in props) System.setProperty("ocm." + k, props[k]);
System.getProperties().put("ocm.daemonStarted", "true");    // no background thread
load(props.agent);

function edit(entries, treeWidth, watch, reload) {
  var tree = new javax.swing.JTree(new javax.swing.tree.DefaultMutableTreeNode("value"));
  var list = new javax.swing.JComboBox(Java.to(entries, "java.lang.Object[]"));
  var row = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
  SwingUtilities.invokeAndWait(function () {
    var w = entries.reduce(function (m, s) { return Math.max(m, SwingUtilities.computeStringWidth(list.getFontMetrics(list.getFont()), s)); }, 0);
    list.setPreferredSize(new Dimension(w + 20, 16));
    row.add(new javax.swing.JLabel("icon"));
    row.add(list);
    row.setPreferredSize(new Dimension(400, 16));
    tree.setSize(treeWidth, 300);
    for (var i = 0; i < watch; i++) System.getProperties().get("ocm.watchEditing")(tree);
    if (reload) { load(props.agent); System.getProperties().get("ocm.watchEditing")(tree); }
    tree.add(row);
    row.setBounds(40, 20, 400, 16);
    row.doLayout();
  });
  var r = {};
  SwingUtilities.invokeAndWait(function () {
    r = { visible: new Rectangle(row.getSize()).contains(list.getBounds()), row: row.getWidth(), list: list.getWidth(), right: row.getX() + row.getWidth(),
          listeners: tree.getContainerListeners().length };
  });
  return r;
}
function check(ok, what, r) {
  print((ok ? "ok   " : "FAIL ") + what + "  " + JSON.stringify(r));
  if (!ok) System.exit(1);
}

var longer = ["wert_01 anzeige_kmh [default]",
              "wert_06 autom_anzeige_bei_nicht_aktiver_pia_einheit_wegstrecke [!(TK#3490 | TK#3488) & !(US & !SA838 | SA812)]"];
var shorter = ["aktiv", "nicht_aktiv"];
var r = edit(longer, 1600, 0);
check(!r.visible, "E-Sys alone puts a long list out of sight (the reason for all this)", r);
r = edit(longer, 1600, 1);
check(r.visible && r.row > 400, "a long list is in its row", r);
r = edit(longer, 500, 1);
check(r.visible && r.right <= 500, "it ends where the window ends", r);
var own = edit(shorter, 1600, 0);
r = edit(shorter, 1600, 1);
check(r.visible && r.row === own.row && r.list === own.list, "a short list stays as E-Sys made it", r);
var n = edit(shorter, 1600, 1).listeners;
check(edit(shorter, 1600, 3).listeners === n, "a tree is watched once", { listeners: n });
r = edit(longer, 1600, 1, true);
check(r.visible && r.listeners === n, "also after agent.js was loaded again (hot reload)", r);
System.exit(0);
