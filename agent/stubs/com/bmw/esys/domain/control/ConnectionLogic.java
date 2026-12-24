package com.bmw.esys.domain.control;

public final class ConnectionLogic {
  public static native ConnectionLogic getInstance();
  public native boolean isConnected();
  public native com.bmw.esys.domain.ConnectionProperties getLastConnection();
  public native void closeConnection() throws Exception;
  public native void reopenConnection();
}
