package com.bmw.esys.domain.psdz;

public class PsdzConnectionFactory {
  public static native PsdzConnectionFactory getInstance() throws Exception;
  public native com.bmw.psdz.api.VehicleId[] requestAvailableVehicles() throws Exception;
}
