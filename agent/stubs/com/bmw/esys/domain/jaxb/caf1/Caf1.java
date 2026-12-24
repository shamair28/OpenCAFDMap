package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class Caf1 {
  private final TSWEHeader header = new TSWEHeader();
  private final TData data = new TData();

  public TSWEHeader getSweHeader() { return header; }

  public TData getData() { return data; }
}
