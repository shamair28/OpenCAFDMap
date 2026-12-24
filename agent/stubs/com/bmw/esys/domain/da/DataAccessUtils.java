package com.bmw.esys.domain.da;

/** E-Sys 3.x: writes its JAXB 1 documents */
public final class DataAccessUtils {
  public static native String write(Object model, boolean formatted) throws Exception;
}
