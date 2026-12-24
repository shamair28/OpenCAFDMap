package com.bmw.esys.domain.jaxb.caf1;

/** Compile-only stand-in for E-Sys's class of this name, never in the jar. A working bean, so the agent's tests run without E-Sys. */
public class TFunction {
  private TStorageInfo storage;
  private TInterpretations read;
  private final java.util.List<CondParam> values = new java.util.ArrayList<>();
  private String name = ".", comment;

  public TStorageInfo getStorageInfo() { return storage; }

  public void setStorageInfo(TStorageInfo v) { storage = v; }

  public TInterpretations getInterpretation() { return read; }

  public void setInterpretation(TInterpretations v) { read = v; }

  public java.util.List<CondParam> getCondParam() { return values; }

  public String getName() { return name; }

  public void setName(String v) { name = v; }

  public String getComment() { return comment; }

  public void setComment(String v) { comment = v; }

  public static class CondParam extends TParamCluster { }
}
