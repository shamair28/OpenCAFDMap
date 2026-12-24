package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TStorageInfo {
  private java.math.BigInteger start, end;
  private Mask mask;

  public java.math.BigInteger getStart() { return start; }

  public void setStart(java.math.BigInteger v) { start = v; }

  public java.math.BigInteger getEnd() { return end; }

  public void setEnd(java.math.BigInteger v) { end = v; }

  public Mask getMask() { return mask; }

  public void setMask(Mask v) { mask = v; }

  public static class Mask {
    private String value;

    public String getValue() { return value; }

    public void setValue(String v) { value = v; }
  }
}
