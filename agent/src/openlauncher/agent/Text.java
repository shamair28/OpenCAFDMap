package openlauncher.agent;

import java.util.Locale;

/** Small text rules shared by the labeller and the tools. They must give the same results as ocm-core's Rust versions. */
final class Text {
  private Text() { }

  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  static String hex(byte[] b) {
    if (b == null || b.length == 0) return "";
    char[] c = new char[b.length * 2];
    for (int i = 0; i < b.length; i++) {
      c[2 * i] = HEX[(b[i] >> 4) & 15];
      c[2 * i + 1] = HEX[b[i] & 15];
    }
    return new String(c);
  }

  static String hex2(int v) {
    return new String(new char[] { HEX[(v >> 4) & 15], HEX[v & 15] });
  }

  static String hex4(int v) {
    return hex2(v >> 8) + hex2(v);
  }

  /** Upper case, zeros in front up to {@code len}. */
  static String pad(String s, int len) {
    String u = s == null ? "" : s.toUpperCase(Locale.ROOT);
    if (u.length() >= len) return u;
    StringBuilder sb = new StringBuilder(len);
    for (int i = u.length(); i < len; i++) sb.append('0');
    return sb.append(u).toString();
  }

  static String pad3(int n) {
    return n < 10 ? "00" + n : n < 100 ? "0" + n : String.valueOf(n);
  }

  static boolean blank(String s) {
    return s == null || s.isEmpty();
  }

  /** Masks as "01100000b": older files have them as hex ("60"). */
  static String normMask(String m) {
    if (m == null) return "";
    if (m.length() == 9 && m.charAt(8) == 'b' && binary(m, 8)) return m;       // the usual form, no copy
    String s = m.trim();
    int n = s.length();
    if (n >= 2 && (s.charAt(n - 1) == 'b' || s.charAt(n - 1) == 'B') && binary(s, n - 1)) return s.toLowerCase(Locale.ROOT);
    if ((n == 1 || n == 2) && isHex(s)) {
      String b = Integer.toBinaryString(Integer.parseInt(s, 16));
      StringBuilder sb = new StringBuilder(9);
      for (int i = b.length(); i < 8; i++) sb.append('0');
      return sb.append(b).append('b').toString();
    }
    return s.toLowerCase(Locale.ROOT);
  }

  private static boolean binary(String s, int len) {
    for (int i = 0; i < len; i++) if (s.charAt(i) != '0' && s.charAt(i) != '1') return false;
    return true;
  }

  static boolean isHex(String s) {
    if (s.isEmpty()) return false;
    for (int i = 0; i < s.length(); i++) if (Character.digit(s.charAt(i), 16) < 0 || s.charAt(i) > 'f') return false;
    return true;
  }

  /** Leading decimal number, or -1. */
  static int number(String s) {
    if (s == null) return -1;
    int i = 0, n = s.length(), v = 0, from;
    while (i < n && s.charAt(i) <= ' ') i++;
    from = i;
    while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9' && v < 100_000_000) v = v * 10 + s.charAt(i++) - '0';
    return i == from ? -1 : v;
  }

  /**
   * Names that only stand in for a missing one: E-Sys's ".", our Group_XXXX / *_Byte_* / {@code <group>_<s>_<e>_<mask>} fallbacks, and bare value
   * numbers ("wert_02", "wert_02 [SA5AC]"). Asked several times for every function and value, so it's written out instead of using regular expressions.
   */
  static boolean isPlaceholder(String n) {
    if (n == null || n.isEmpty() || n.equals(".") || n.equals("custom_wert")) return true;
    int len = n.length();
    char last = n.charAt(len - 1);
    if (len == 10 && n.startsWith("Group_") && isHex(n.substring(6))) return true;
    if (last >= '0' && last <= '9' && threeNumbers(n)) return true;
    return bareValue(n) || n.contains("_Byte_");
  }

  /** {@code .+_\d+_\d+_\d+} */
  private static boolean threeNumbers(String n) {
    int i = n.length();
    for (int k = 0; k < 3; k++) {
      int e = i;
      while (i > 0 && n.charAt(i - 1) >= '0' && n.charAt(i - 1) <= '9') i--;
      if (i == e || i == 0 || n.charAt(i - 1) != '_') return false;
      i--;
    }
    if (i == 0) return false;
    for (int k = 0; k < i; k++) { char c = n.charAt(k); if (c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029') return false; }
    return true;
  }

  /** {@code \*?\s*wert_\d+(\s*\[[^\]]*\])?} */
  private static boolean bareValue(String n) {
    int i = 0, len = n.length();
    if (i < len && n.charAt(i) == '*') i++;
    while (i < len && space(n.charAt(i))) i++;
    if (!n.startsWith("wert_", i)) return false;
    i += 5;
    int d = i;
    while (i < len && n.charAt(i) >= '0' && n.charAt(i) <= '9') i++;
    if (i == d) return false;
    if (i == len) return true;
    while (i < len && space(n.charAt(i))) i++;
    return i < len && n.charAt(i) == '[' && n.indexOf(']', i) == len - 1;
  }

  static boolean space(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r') || c == '\u00a0' || c == '\ufeff' || Character.isSpaceChar(c);
  }

  static String html(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
