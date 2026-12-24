package com.bmw.esys.domain.base.caf;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. */
public interface TInterpretations {
  String getParamName();

  void setParamName(String v);

  TValue getValues();

  void setValues(TValue v);
}
