package com.bmw.esys.domain.jaxb.fp;

public class TCategory {
  public native java.util.List<Crit> getCrit();
  public native short getVal();
  public native void setName(String v);
  public native void setNameEN(String v);

  public static class Crit {
    public native int getVal();
    public native void setName(String v);
    public native void setNameEN(String v);
  }
}
