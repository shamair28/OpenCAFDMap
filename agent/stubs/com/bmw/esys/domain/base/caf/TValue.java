package com.bmw.esys.domain.base.caf;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. JAXB 1: its lists have no types. */
@SuppressWarnings("rawtypes")
public interface TValue {
  java.util.List getUnitVal();

  interface UnitValType {
    byte[] getValue();

    void setValue(byte[] v);
  }
}
