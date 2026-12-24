package com.bmw.esys.domain.base.fal;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. */
public interface TFzgAuftrag {
  THeader getHeader();

  void setHeader(THeader v);

  StandardFAType getStandardFA();

  void setStandardFA(StandardFAType v);

  interface StandardFAType extends TStandardFA { }
}
