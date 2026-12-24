package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TDatagroup {
  private final java.util.List<Function> functions = new java.util.ArrayList<>();
  private String name = ".", address, datagroupClass = "CODING";

  public java.util.List<Function> getFunction() { return functions; }

  public String getName() { return name; }

  public void setName(String v) { name = v; }

  public String getAddress() { return address; }

  public void setAddress(String v) { address = v; }

  public String getDatagroupClass() { return datagroupClass; }

  public void setDatagroupClass(String v) { datagroupClass = v; }

  public static class Function extends TFunction { }
}
