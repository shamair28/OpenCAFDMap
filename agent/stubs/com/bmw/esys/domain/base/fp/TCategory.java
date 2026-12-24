package com.bmw.esys.domain.base.fp;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. JAXB 1: its lists have no types. */
@SuppressWarnings("rawtypes")
public interface TCategory {
  java.util.List getCrit();

  short getVal();

  void setVal(short v);

  String getName();

  void setName(String v);

  String getNameEN();

  void setNameEN(String v);

  interface CritType {
    int getVal();

    void setVal(int v);

    String getName();

    void setName(String v);

    String getNameEN();

    void setNameEN(String v);
  }
}
