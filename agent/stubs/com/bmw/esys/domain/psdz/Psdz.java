package com.bmw.esys.domain.psdz;

/** E-Sys 3.x: all of PsdZ in one class */
public class Psdz {
  public static native Psdz getInstance() throws Exception;

  public static native boolean isConnected();

  public native void setPsdzRoot() throws Exception;

  public native org.w3c.dom.Document decryptVerifyCAF(java.io.File f) throws Exception;

  public native com.bmw.esys.domain.jaxb.svt.TSVT generateSvtSoll(com.bmw.esys.domain.base.fal.TFaList.Id fa, String iStep) throws Exception;

  public native String[] getPossibleIStufe(com.bmw.psdz.api.data.FA fa) throws Exception;

  public native void closeConnection() throws Exception;

  public native boolean reopenConnection() throws Exception;

  public native com.bmw.psdz.api.VehicleId[] requestAvailableVehicles() throws Exception;
}
