package com.bmw.esys.domain.base.fp;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. */
public interface TFzgProfil {
  HeaderType getHeader();

  void setHeader(HeaderType v);

  StandardFPType getStandardFP();

  void setStandardFP(StandardFPType v);

  interface HeaderType extends THeader { }

  interface StandardFPType extends TStandardFP { }
}
