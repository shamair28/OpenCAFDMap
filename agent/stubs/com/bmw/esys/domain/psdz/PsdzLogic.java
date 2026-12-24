package com.bmw.esys.domain.psdz;

public class PsdzLogic {
  public static native PsdzLogic getInstance() throws Exception;
  public native org.w3c.dom.Document decryptVerifyCAF(java.io.File f) throws Exception;
  public native com.bmw.esys.domain.jaxb.svt.TSVT generateSvtTarget(com.bmw.esys.domain.jaxb.fal.TFaList.Id fa, String iStep) throws Exception;
  public native String[] getPossibleIStufe(com.bmw.psdz.api.data.FA fa) throws Exception;
}
