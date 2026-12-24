package openlauncher.agent;

import com.bmw.esys.domain.ConnectionProperties;
import com.bmw.esys.domain.jaxb.svt.TSVT;
import com.bmw.psdz.api.VehicleId;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;

/**
 * E-Sys's own PsdZ: reading the user's PSdZData (the decrypted files stay in the workspace on this computer), target SVTs, and the connection to the car.
 * The way in differs between E-Sys versions: {@link Psdz25} for 25.x and 26.x, {@link Psdz3} for 3.x.
 */
final class Psdz {
  private Psdz() { }

  abstract static class Api {
    /** Loads the PSdZData, in a process that isn't a running E-Sys (that one has done it). */
    abstract void start() throws Exception;

    /** the folder with "psdzdata" in it */
    abstract File root() throws Exception;

    abstract Document decrypt(File f) throws Exception;

    /** the SVT a car with this vehicle order should have at an I-step */
    abstract TSVT target(Orders.Order o, String iStep) throws Exception;

    abstract String[] iSteps(Orders.Order o) throws Exception;

    // ---- the connection E-Sys has to a car

    abstract boolean connected() throws Exception;

    abstract void disconnect() throws Exception;

    /** opens the connection again as it was */
    abstract void reconnect() throws Exception;

    /** what E-Sys connected with; null: not known here */
    abstract ConnectionProperties connection() throws Exception;

    /** another way E-Sys names the car it's connected to, next to its gateway VIN */
    abstract String vehicleInfo(ConnectionProperties c);

    /** the cars E-Sys's Open Connection dialog found; null: not kept */
    abstract VehicleId[] knownCars() throws Exception;

    /** searches the network for cars, as E-Sys's Open Connection dialog does: slow */
    abstract VehicleId[] findCars() throws Exception;
  }

  /** {@code PsdzConfiguration.getInstance()} tells: E-Sys 3.35 has a class of that name too, without it */
  static final Api API = Esys.hasMethod("com.bmw.esys.domain.psdz.PsdzConfiguration", "getInstance") ? new Psdz25() : new Psdz3();

  static File cafdFolder() throws Exception {
    return new File(API.root(), "psdzdata" + File.separator + "swe" + File.separator + "cafd");
  }

  /** the CAFD's file in PSdZData (it may not exist) */
  static File cafdFile(Labeller.Id id) throws Exception {
    return new File(cafdFolder(), "cafd_" + id.cafd.toLowerCase(Locale.ROOT) + ".caf." + id.version);
  }

  static Document decrypt(File f) throws Exception {
    return API.decrypt(f);
  }

  private static final TransformerFactory FACTORY = TransformerFactory.newInstance();

  static Transformer transformer() throws Exception {
    synchronized (FACTORY) { return FACTORY.newTransformer(); }
  }

  /** Writes through a temporary file, so a half-written file never has the real name. */
  static void write(Document doc, File file, boolean gzip, Transformer tf) throws Exception {
    writeFile(file, out -> {
      OutputStream o = gzip ? new GZIPOutputStream(out, 32768) : out;
      tf.transform(new DOMSource(doc), new StreamResult(o));
      if (gzip) ((GZIPOutputStream) o).finish();
    });
  }

  interface Writer { void to(OutputStream out) throws Exception; }

  static void writeFile(File file, Writer w) throws Exception {
    File dir = file.getAbsoluteFile().getParentFile();
    Files.createDirectories(dir.toPath());
    Path tmp = Files.createTempFile(dir.toPath(), ".openlauncher-", ".tmp");
    try {
      try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp), 65536)) { w.to(out); }
      Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }
}
