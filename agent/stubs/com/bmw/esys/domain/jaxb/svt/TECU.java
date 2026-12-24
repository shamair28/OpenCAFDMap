package com.bmw.esys.domain.jaxb.svt;

public class TECU {
  public native String getBaseVariant();
  public native DiagnosticAddresses getDiagnosticAddresses();
  public native TSVK getStandardSVK();

  public static class DiagnosticAddresses {
    public native java.util.List<TDiagnosticAddress> getDiagnosticAddress();
  }
}
