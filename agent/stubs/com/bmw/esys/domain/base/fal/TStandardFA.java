package com.bmw.esys.domain.base.fal;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. JAXB 1: its lists have no types. */
@SuppressWarnings("rawtypes")
public interface TStandardFA {
  String getSeries();

  void setSeries(String v);

  String getTypeKey();

  void setTypeKey(String v);

  String getTimeCriteria();

  void setTimeCriteria(String v);

  SaCodesType getSaCodes();

  void setSaCodes(SaCodesType v);

  HoCodesType getHoCodes();

  void setHoCodes(HoCodesType v);

  ECodesType getECodes();

  void setECodes(ECodesType v);

  interface SaCodesType {
    java.util.List getSaCode();
  }

  interface HoCodesType {
    java.util.List getHoCode();
  }

  interface ECodesType {
    java.util.List getECode();
  }
}
