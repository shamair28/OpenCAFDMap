package com.bmw.esys.gui.outlookbar;

public class OutlookBarPanel extends javax.swing.JPanel {
  public final native int addBar(String name, javax.swing.JComponent content);
  public final native void removeBar(String name);
  public final native void setVisibleBar(int index);
}
