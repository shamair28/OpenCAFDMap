package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TValue {
  private final java.util.List<UnitVal> units = new java.util.ArrayList<>();

  public java.util.List<UnitVal> getUnitVal() { return units; }

  public static class UnitVal {
    private byte[] value;

    public byte[] getValue() { return value; }

    public void setValue(byte[] v) { value = v; }
  }
}
