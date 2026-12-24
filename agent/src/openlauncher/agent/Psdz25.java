package openlauncher.agent;

import com.bmw.esys.domain.ConnectionProperties;
import com.bmw.esys.domain.control.ConnectionLogic;
import com.bmw.esys.domain.fa.FalLogic;
import com.bmw.esys.domain.jaxb.fal.TFaList;
import com.bmw.esys.domain.jaxb.svt.TSVT;
import com.bmw.esys.domain.psdz.PsdzConfiguration;
import com.bmw.esys.domain.psdz.PsdzConnectionFactory;
import com.bmw.esys.domain.psdz.PsdzLogic;
import com.bmw.psdz.api.VehicleId;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import org.w3c.dom.Document;

/** PsdZ in E-Sys 25.x and 26.x */
final class Psdz25 extends Psdz.Api {
  @Override void start() throws Exception { PsdzConfiguration.getInstance().setPsdzRoot(); }

  @Override File root() throws Exception { return PsdzConfiguration.getInstance().getRoot(); }

  @Override Document decrypt(File f) throws Exception { return PsdzLogic.getInstance().decryptVerifyCAF(f); }

  /** E-Sys 24.04 has the older name */
  static final String TARGET = Esys.hasMethod(PsdzLogic.class.getName(), "generateSvtTarget", TFaList.Id.class, String.class) ? "generateSvtTarget" : "generateSvtSoll";

  @Override TSVT target(Orders.Order o, String iStep) throws Exception {
    try {
      return (TSVT) PsdzLogic.class.getMethod(TARGET, TFaList.Id.class, String.class).invoke(PsdzLogic.getInstance(), o.model(), iStep);
    } catch (InvocationTargetException e) {
      throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
    }
  }

  @Override String[] iSteps(Orders.Order o) throws Exception { return PsdzLogic.getInstance().getPossibleIStufe(FalLogic.getModelAsPsdz((TFaList.Id) o.model())); }

  @Override boolean connected() { return ConnectionLogic.getInstance().isConnected(); }

  @Override void disconnect() throws Exception { ConnectionLogic.getInstance().closeConnection(); }

  @Override void reconnect() { ConnectionLogic.getInstance().reopenConnection(); }

  @Override ConnectionProperties connection() { return ConnectionLogic.getInstance().getLastConnection(); }

  @Override String vehicleInfo(ConnectionProperties c) { return c.getVehicleInfo(); }

  @Override VehicleId[] knownCars() {
    Object v = Esys.get(ConnectionLogic.getInstance(), ConnectionLogic.class, "connectionVin");
    return v instanceof VehicleId[] ? (VehicleId[]) v : null;
  }

  @Override VehicleId[] findCars() throws Exception { return PsdzConnectionFactory.getInstance().requestAvailableVehicles(); }
}
