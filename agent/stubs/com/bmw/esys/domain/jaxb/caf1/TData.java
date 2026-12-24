package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TData {
  private final java.util.List<Datagroup> groups = new java.util.ArrayList<>();

  public java.util.List<Datagroup> getDatagroup() { return groups; }

  public static class Datagroup extends TDatagroup { }
}
