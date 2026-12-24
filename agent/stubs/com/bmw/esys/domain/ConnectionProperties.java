package com.bmw.esys.domain;

public class ConnectionProperties {
  public final native String getGatewayVin();
  public final native String getSeries();
  public final native String getUrl();
  public final native String getVehicleInfo();

  /** E-Sys 3.x writes it this way */
  public final native String getVehicleinfo();
}
