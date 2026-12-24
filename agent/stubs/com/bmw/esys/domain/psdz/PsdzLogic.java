package com.bmw.esys.domain.psdz;

public class PsdzLogic {
  public static native PsdzLogic getInstance() throws Exception;
  public native org.w3c.dom.Document decryptVerifyCAF(java.io.File f) throws Exception;
  public native String[] getPossibleIStufe(com.bmw.psdz.api.data.FA fa) throws Exception;
}
