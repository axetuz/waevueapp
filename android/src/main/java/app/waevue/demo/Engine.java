package app.waevue.demo;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The Go core (android/backend). The names are part of its interface: do not rename or move this class. */
public final class Engine {
    static { System.loadLibrary("waevue"); }
    public static boolean run(int fd, String directory, byte[] json) {
        return launch(fd, directory, json, 1400, false, new byte[0]);
    }
    public static native boolean launch(int fd, String directory, byte[] json, int mtu, boolean ads, byte[] routes);
    public static native void stop();
    public static native long traffic(int index);
    /** Handshake through a temporary core, in ms. -1 when the server does not answer. */
    public static native int probe(String directory, byte[] json);
    /** "ms\nip\ncountry" through the running core, null without a session. */
    public static native byte[] info(boolean full);
    public static native int ipv6();
    public static native int directPing(String ip, int port, boolean udp);
    public static native byte[] check(String ip, int port, boolean tls, String sni);
    public static native void logLevel(int level, boolean access);
    public static native byte[] logs(long after);
    public static native void clearLogs();
    /** The categories of geoip.dat and geosite.dat, a line each: "ip\tru\t23361", "site\tgoogle\t1068\tads,cn". */
    public static native byte[] geoIndex(String directory);
    /** Where a routing rule belongs: 1 is a domain, 2 is an address, 0 is not a rule. */
    public static native int ruleKind(String rule);
    /** Returns unused memory of the core to the system. */
    public static native void trim();
    public static native void note(int severity, String line);

    public static String text(byte[] raw) { return raw==null ? null : new String(raw, UTF_8); }

    public static void log(String line) { note(2, line); }
    public static void error(String line) { note(1, line); }
}
