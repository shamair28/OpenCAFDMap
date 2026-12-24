package com.bmw.esys.domain.fa;

public class FalLogic extends com.bmw.esys.domain.AbstractLogicJaxb2 {
  public final native com.bmw.esys.domain.jaxb.fal.TFaList.Id getActivatedFa();
  public final native void activate(com.bmw.esys.domain.jaxb.fal.TFaList.Id v);
  public static native com.bmw.psdz.api.data.FA getModelAsPsdz(com.bmw.esys.domain.jaxb.fal.TFaList.Id v) throws Exception;
}
