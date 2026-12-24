package com.bmw.esys.domain.base.caf;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. JAXB 1: its lists have no types. */
@SuppressWarnings("rawtypes")
public interface TFunction {
  java.util.List getCondParam();

  String getName();

  void setName(String v);

  String getComment();

  void setComment(String v);

  TStorageInfo getStorageInfo();

  void setStorageInfo(TStorageInfo v);

  TInterpretations getInterpretation();

  void setInterpretation(TInterpretations v);
}
