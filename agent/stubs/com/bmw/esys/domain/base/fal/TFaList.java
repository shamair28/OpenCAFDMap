package com.bmw.esys.domain.base.fal;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. JAXB 1: its lists have no types. */
@SuppressWarnings("rawtypes")
public interface TFaList {
  java.util.List getId();

  interface Id extends IdType { }

  interface IdType {
    TFzgAuftrag getFa();

    void setFa(TFzgAuftrag v);
  }
}
