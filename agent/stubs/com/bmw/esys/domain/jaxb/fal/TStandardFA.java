package com.bmw.esys.domain.jaxb.fal;

public class TStandardFA {
  public native String getSeries();
  public native String getTypeKey();
  public native void setTypeKey(String v);
  public native String getTimeCriteria();
  public native void setTimeCriteria(String v);
  public native SaCodes getSaCodes();
  public native void setSaCodes(SaCodes v);
  public native HoCodes getHoCodes();
  public native void setHoCodes(HoCodes v);
  public native ECodes getECodes();
  public native void setECodes(ECodes v);

  public static class SaCodes {
    public native java.util.List<String> getSaCode();
  }

  public static class HoCodes {
    public native java.util.List<String> getHoCode();
  }

  public static class ECodes {
    public native java.util.List<String> getECode();
  }
}
