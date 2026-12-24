package com.bmw.esys.commons;

public final class PropertyManager {
  public static native String getProperty(String key);
  public static native void setProperty(String key, String value);
}
