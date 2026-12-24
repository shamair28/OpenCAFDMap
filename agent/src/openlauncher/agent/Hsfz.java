package openlauncher.agent;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A diagnostic connection to the car's gateway over ENET (HSFZ, TCP 6801). A frame is a 4-byte length of what follows the control word, a 2-byte control
 * word (0x0001 diagnostic message, 0x0002 acknowledge, 0x0012 alive check), then source, target and the UDS bytes.
 */
final class Hsfz implements Closeable {
  static final int TESTER = 0xF4, FUNCTIONAL = 0xDF;

  static final class Address {
    final String host;
    final int port;

    Address(String host, int port) { this.host = host; this.port = port; }

    @Override public String toString() { return host + ":" + port; }
  }

  private static final Pattern URL = Pattern.compile("^(?:tcp://)?([^:/\\s]+)(?::(\\d+))?");

  static Address address(String url) {
    Matcher m = URL.matcher(url == null ? "" : url.trim());
    return m.find() ? new Address(m.group(1), m.group(2) == null ? 6801 : Integer.parseInt(m.group(2))) : null;
  }

  final Address where;
  private final Socket socket = new Socket();
  private final DataInputStream in;
  private final DataOutputStream out;

  Hsfz(String url) throws IOException {
    where = address(url);
    if (where == null) throw new IOException("no gateway address");
    try {
      socket.connect(new InetSocketAddress(where.host, where.port), 4000);
      socket.setTcpNoDelay(true);
      in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
      out = new DataOutputStream(new java.io.BufferedOutputStream(socket.getOutputStream()));
    } catch (IOException e) {
      close();
      throw e;
    }
  }

  private void send(int control, byte... body) throws IOException {
    out.writeInt(body.length);
    out.writeShort(control);
    out.write(body);
    out.flush();
  }

  private int control;

  /** the next frame's body, or null when nothing arrives within {@code ms} */
  private byte[] next(long ms) throws IOException {
    long end = System.currentTimeMillis() + Math.max(1, ms);
    while (true) {
      socket.setSoTimeout((int) Math.max(1, end - System.currentTimeMillis()));
      try {
        int len = in.readInt();
        control = in.readUnsignedShort();
        if (len < 0 || len > 1 << 20) throw new IOException("unexpected frame from the gateway (" + len + " bytes)");
        byte[] body = new byte[len];
        in.readFully(body);
        if (control != 0x0012) return body;
        send(0x0013, (byte) 0, (byte) TESTER);           // alive check
      } catch (SocketTimeoutException e) {
        return null;
      }
    }
  }

  /**
   * Sends one request and collects the answers: address -> response as hex. A request to one module ends with its answer; a functional one (0xDF) waits
   * until the car goes quiet.
   */
  Map<Integer, String> ask(int target, String uds, int maxMs, int quietMs) throws IOException {
    boolean functional = target == FUNCTIONAL;
    Map<Integer, String> got = new TreeMap<>();
    Set<Integer> pending = new HashSet<>();
    byte[] req = new byte[2 + uds.length() / 2];
    req[0] = (byte) TESTER;
    req[1] = (byte) target;
    for (int i = 0; i < uds.length() / 2; i++) req[2 + i] = (byte) Integer.parseInt(uds.substring(2 * i, 2 * i + 2), 16);
    long now = System.currentTimeMillis(), deadline = now + maxMs, last = now;
    send(0x0001, req);
    while (true) {
      now = System.currentTimeMillis();
      if (now >= deadline) break;                        // nothing (more) within the time allowed
      long wait = deadline - now;
      if (functional && !got.isEmpty() && pending.isEmpty()) {
        if (now - last >= quietMs) break;                // answers came: stop once the car goes quiet
        wait = Math.min(wait, quietMs - (now - last));
      }
      byte[] f = next(wait);
      if (f == null || control == 0x0002) continue;      // 0x0002: the gateway's acknowledge
      if (control >= 0x0040 && control <= 0x0045) throw new IOException("gateway refused the request (HSFZ 0x" + Integer.toHexString(control) + ")");
      if (control != 0x0001 || f.length < 3 || (f[1] & 0xFF) != TESTER) continue;
      int src = f[0] & 0xFF;
      if (!functional && src != target) continue;
      String resp = Text.hex(java.util.Arrays.copyOfRange(f, 2, f.length));
      last = System.currentTimeMillis();
      if (resp.length() == 6 && resp.startsWith("7F") && resp.endsWith("78")) {        // response pending
        pending.add(src);
        deadline = last + maxMs;
        continue;
      }
      pending.remove(src);
      got.put(src, resp);
      if (!functional) break;
    }
    return got;
  }

  String askOne(int target, String uds) throws IOException { return ask(target, uds, 4000, 400).get(target); }

  @Override public void close() {
    try { socket.close(); } catch (IOException e) { /* closing anyway */ }
  }
}
