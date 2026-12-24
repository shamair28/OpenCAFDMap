package com.bmw.esys.domain;

public abstract class AbstractLogicJaxb2 extends AbstractLogicCommon implements ILogicXml {
  public native String marshal() throws Exception;
}
