package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TInterpretations {
  private String paramName = ".";
  private TValue values;

  public String getParamName() { return paramName; }

  public void setParamName(String v) { paramName = v; }

  public TValue getValues() { return values; }

  public void setValues(TValue v) { values = v; }
}
