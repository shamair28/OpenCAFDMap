package com.bmw.esys.domain.fa;

/**
 * Its base class is AbstractLogicJaxb2 in E-Sys 25.x and 26.x and AbstractLogic in 3.x: here it's what both have. The overloads with
 * {@code base.fal} types are E-Sys 3.x's, the others the newer ones'.
 */
public class FalLogic extends com.bmw.esys.domain.AbstractLogicCommon implements com.bmw.esys.domain.ILogicXml {
  public final native com.bmw.esys.domain.jaxb.fal.TFaList.Id getActivatedFa();

  public final native void activate(com.bmw.esys.domain.jaxb.fal.TFaList.Id v);

  public final native void activate(com.bmw.esys.domain.base.fal.TFaList.Id v);

  public static native com.bmw.psdz.api.data.FA getModelAsPsdz(com.bmw.esys.domain.jaxb.fal.TFaList.Id v) throws Exception;

  public static native com.bmw.psdz.api.data.FA getModelAsPsdz(com.bmw.esys.domain.base.fal.TFaList.Id v) throws Exception;
}
