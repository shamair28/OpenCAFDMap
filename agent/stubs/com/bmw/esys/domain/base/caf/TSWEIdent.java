package com.bmw.esys.domain.base.caf;

/** Compile-only stand-in for the E-Sys 3.x interface of this name, never in the jar. */
public interface TSWEIdent {
  String getId();

  void setId(String v);

  String getMainVersion();

  void setMainVersion(String v);

  String getSubVersion();

  void setSubVersion(String v);

  String getPatchVersion();

  void setPatchVersion(String v);
}
