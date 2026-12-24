package com.bmw.esys.domain.jaxb.fal;

public class TFzgAuftrag {
  public native THeader getHeader();
  public native StandardFA getStandardFA();

  public static class StandardFA extends TStandardFA { }
}
