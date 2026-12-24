package com.bmw.esys.domain.jaxb.fp;

public class TFzgProfil {
  public native Header getHeader();
  public native StandardFP getStandardFP();

  public static class Header extends THeader { }

  public static class StandardFP extends TStandardFP { }
}
