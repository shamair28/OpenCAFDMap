package com.bmw.esys.domain.base.caf;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. JAXB 1: its lists have no types. */
@SuppressWarnings("rawtypes")
public interface TDatagroup {
  java.util.List getFunction();

  String getAddress();

  void setAddress(String v);

  String getDatagroupClass();

  void setDatagroupClass(String v);

  String getName();

  void setName(String v);
}
