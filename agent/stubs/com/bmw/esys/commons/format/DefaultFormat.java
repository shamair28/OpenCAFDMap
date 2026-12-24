package com.bmw.esys.commons.format;

public class DefaultFormat implements IFormat {
  public native Object parseObject(String s) throws java.text.ParseException;
  public native String format(Object v);
}
