package com.bmw.esys.commons.format;

public interface IFormat {
  Object parseObject(String s) throws java.text.ParseException;
  String format(Object v);
}
