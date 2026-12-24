package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TSWEHeader {
  private final TSWEIdent ident = new TSWEIdent();
  private String ecuName;

  public TSWEIdent getCafIdent() { return ident; }

  public String getEcuName() { return ecuName; }

  public void setEcuName(String v) { ecuName = v; }
}
