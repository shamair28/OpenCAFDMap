package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TSWEIdent {
  private String id, main, sub, patch;

  public String getId() { return id; }

  public void setId(String v) { id = v; }

  public String getMainVersion() { return main; }

  public void setMainVersion(String v) { main = v; }

  public String getSubVersion() { return sub; }

  public void setSubVersion(String v) { sub = v; }

  public String getPatchVersion() { return patch; }

  public void setPatchVersion(String v) { patch = v; }
}
