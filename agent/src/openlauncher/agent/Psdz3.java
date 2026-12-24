package openlauncher.agent;

import com.bmw.esys.domain.ConnectionProperties;
import com.bmw.esys.domain.base.fal.TFaList;
import com.bmw.esys.domain.fa.FalLogic;
import com.bmw.esys.domain.jaxb.svt.TSVT;
import com.bmw.esys.domain.psdz.Psdz;
import com.bmw.psdz.api.VehicleId;
import java.io.File;
import org.w3c.dom.Document;

/** PsdZ in E-Sys 3.x: one class for all of it */
final class Psdz3 extends openlauncher.agent.Psdz.Api {
  @Override void start() throws Exception { Psdz.getInstance().setPsdzRoot(); }

  @Override File root() throws Exception {
    Object r = Esys.call(Psdz.getInstance(), "getRoot");
    if (!(r instanceof File)) throw new IllegalStateException("E-Sys's PSdZData folder isn't known");
    return (File) r;
  }

  @Override Document decrypt(File f) throws Exception { return Psdz.getInstance().decryptVerifyCAF(f); }

  @Override TSVT target(Orders.Order o, String iStep) throws Exception { return Psdz.getInstance().generateSvtSoll((TFaList.Id) o.model(), iStep); }

  @Override String[] iSteps(Orders.Order o) throws Exception { return Psdz.getInstance().getPossibleIStufe(FalLogic.getModelAsPsdz((TFaList.Id) o.model())); }

  @Override boolean connected() { return Psdz.isConnected(); }

  @Override void disconnect() throws Exception { Psdz.getInstance().closeConnection(); }

  @Override void reconnect() throws Exception { Psdz.getInstance().reopenConnection(); }

  /** E-Sys's window has it ({@link Esys#currentConnection}); a connection by VIN gets its address filled in when it's opened */
  @Override ConnectionProperties connection() { return null; }

  @Override String vehicleInfo(ConnectionProperties c) { return c.getVehicleinfo(); }

  @Override VehicleId[] knownCars() { return null; }

  @Override VehicleId[] findCars() throws Exception { return Psdz.getInstance().requestAvailableVehicles(); }
}
