package openlauncher.agent;

import com.bmw.esys.domain.psdz.PsdzConfiguration;
import com.bmw.esys.domain.psdz.PsdzLogic;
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

/** Reading the user's own PSdZData with E-Sys's own PsdZ. The decrypted files stay in the workspace on this computer. */
final class Psdz {
  private Psdz() { }

  static File cafdFolder() throws Exception {
    return new File(PsdzConfiguration.getInstance().getRoot(), "psdzdata" + File.separator + "swe" + File.separator + "cafd");
  }

  /** the CAFD's file in PSdZData (it may not exist) */
  static File cafdFile(Labeller.Id id) throws Exception {
    return new File(cafdFolder(), "cafd_" + id.cafd.toLowerCase(Locale.ROOT) + ".caf." + id.version);
  }

  static Document decrypt(File f) throws Exception {
    return PsdzLogic.getInstance().decryptVerifyCAF(f);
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
