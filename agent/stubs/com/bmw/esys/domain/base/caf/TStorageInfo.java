package com.bmw.esys.domain.base.caf;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. */
public interface TStorageInfo {
  java.math.BigInteger getStart();

  void setStart(java.math.BigInteger v);

  java.math.BigInteger getEnd();

  void setEnd(java.math.BigInteger v);

  MaskType getMask();

  void setMask(MaskType v);

  interface MaskType {
    String getValue();

    void setValue(String v);
  }
}
