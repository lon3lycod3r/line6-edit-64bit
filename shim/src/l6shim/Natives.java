package l6shim;

import javax.sound.midi.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/**
 * Pure-Java replacements for the 32-bit native libraries shipped with
 * Line 6 Edit 3.06 (L6MIDIJava, L6PlatformUtils, L6Dbg, L6EmbeddedUtils).
 * MIDI goes through javax.sound.midi, which uses CoreMIDI on macOS.
 *
 * Device detection mirrors the original native code: a Universal Device
 * Inquiry (F0 7E 7F 06 01 F7) is sent and Line 6 replies (manufacturer
 * 00 01 0C) are turned into product IDs and version numbers the same way.
 */
public final class Natives {

    static final boolean TRACE = Boolean.getBoolean("l6shim.trace");
    static void trace(String s) { if (TRACE) System.err.println("[l6shim] " + s); }

    // ------------------------------------------------------------------
    // MIDI engine instances
    // ------------------------------------------------------------------

    static final class Detected { int id; int version; int channel; }

    static final class Inst {
        final int handle;
        MidiDevice inDev, outDev;
        Receiver out;
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<byte[]>();
        byte[] sysexBuf = null;
        int channel = 0;
        final List<Detected> detected = new CopyOnWriteArrayList<Detected>();
        volatile boolean detecting = false;
        int current = -1;
        final java.io.ByteArrayOutputStream outSysex = new java.io.ByteArrayOutputStream();
        boolean inOutSysex = false;
        Inst(int h) { handle = h; }
    }

    static final Map<Integer, Inst> instances = new ConcurrentHashMap<Integer, Inst>();
    static int nextHandle = 1;
    static int sendWaitMode = 1; // 0=instant, 1=1x wire speed, 2=2x, 3=4x, 4=8x

    static Inst inst(int h) { return instances.get(h); }

    // ---- device enumeration -------------------------------------------

    static boolean isHardware(MidiDevice d) {
        return !(d instanceof Sequencer) && !(d instanceof Synthesizer);
    }

    /** Returns unique display names mapped to device infos, for inputs or outputs. */
    static LinkedHashMap<String, MidiDevice.Info> ports(boolean inputs) {
        LinkedHashMap<String, MidiDevice.Info> map = new LinkedHashMap<String, MidiDevice.Info>();
        for (MidiDevice.Info info : MidiSystem.getMidiDeviceInfo()) {
            try {
                MidiDevice d = MidiSystem.getMidiDevice(info);
                if (!isHardware(d)) continue;
                int n = inputs ? d.getMaxTransmitters() : d.getMaxReceivers();
                if (n == 0) continue;
                String name = info.getName();
                if (name == null || name.length() == 0) name = info.getDescription();
                String unique = name;
                for (int i = 2; map.containsKey(unique); i++) unique = name + " (" + i + ")";
                map.put(unique, info);
            } catch (Exception e) {
                trace("skip device " + info + ": " + e);
            }
        }
        return map;
    }

    public static void L6MIDIJava_native_StaticInit(int n) { trace("StaticInit " + n); }
    public static void L6MIDIJava_native_StaticDestroy() {
        for (Inst i : instances.values()) closeInst(i);
    }
    public static String[] L6MIDIJava_native_GetOutNames() {
        return ports(false).keySet().toArray(new String[0]);
    }
    public static String[] L6MIDIJava_native_GetInNames() {
        return ports(true).keySet().toArray(new String[0]);
    }
    // No Line 6 USB ("L6HW") devices: the Flextone II is plain MIDI.
    public static String[] L6MIDIJava_native_GetL6HWDeviceNames() { return new String[0]; }
    public static int[] L6MIDIJava_native_GetL6HWDeviceProperties() { return new int[0]; }
    public static int[] L6MIDIJava_native_GetL6HWDeviceIDs() { return new int[0]; }
    public static int[] L6MIDIJava_native_GetL6HWDeviceExpectedIDs() { return new int[0]; }
    public static void L6MIDIJava_native_SetSendWaitMode(int m) { sendWaitMode = m; }

    public static synchronized int L6MIDIJava_native_CreateInstance(Object self) {
        int h = nextHandle++;
        instances.put(h, new Inst(h));
        return h;
    }

    public static void L6MIDIJava_native_DestroyInstance(Object self, int h) {
        Inst i = instances.remove(h);
        if (i != null) closeInst(i);
    }

    public static boolean L6MIDIJava_native_Open(Object self, int h, String outName, String inName) {
        Inst i = inst(h);
        if (i == null) return false;
        closeInst(i);
        trace("Open out='" + outName + "' in='" + inName + "'");
        try {
            MidiDevice.Info outInfo = ports(false).get(outName);
            MidiDevice.Info inInfo = ports(true).get(inName);
            if (outInfo == null || inInfo == null) {
                trace("port not found");
                return false;
            }
            MidiDevice od = MidiSystem.getMidiDevice(outInfo);
            od.open();
            i.outDev = od;
            i.out = od.getReceiver();
            MidiDevice id = MidiSystem.getMidiDevice(inInfo);
            id.open();
            i.inDev = id;
            id.getTransmitter().setReceiver(new InReceiver(i));
            return true;
        } catch (Exception e) {
            System.err.println("[l6shim] could not open MIDI ports: " + e);
            closeInst(i);
            return false;
        }
    }

    public static boolean L6MIDIJava_native_OpenL6HW(Object self, int h, int idx) { return false; }

    public static void L6MIDIJava_native_Close(Object self, int h) {
        Inst i = inst(h);
        if (i != null) closeInst(i);
    }

    static void closeInst(Inst i) {
        try { if (i.out != null) i.out.close(); } catch (Exception e) { }
        try { if (i.outDev != null) i.outDev.close(); } catch (Exception e) { }
        try { if (i.inDev != null) i.inDev.close(); } catch (Exception e) { }
        i.out = null; i.outDev = null; i.inDev = null;
        i.sysexBuf = null;
        i.inOutSysex = false;
        i.queue.clear();
    }

    public static byte[] L6MIDIJava_native_WaitForMIDI(Object self, int h, int timeoutMs) {
        Inst i = inst(h);
        if (i == null) { sleep(timeoutMs); return null; }
        try {
            return timeoutMs <= 0 ? i.queue.poll() : i.queue.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            return null;
        }
    }

    // ---- incoming MIDI ------------------------------------------------

    static final class InReceiver implements Receiver {
        final Inst i;
        InReceiver(Inst i) { this.i = i; }
        public void close() { }
        public void send(MidiMessage msg, long ts) {
            byte[] b = msg.getMessage();
            if (b == null || b.length == 0) return;
            int status = b[0] & 0xFF;
            if (status == 0xF0) {
                i.sysexBuf = b;
                if ((b[b.length - 1] & 0xFF) == 0xF7) finishSysex();
            } else if (status == 0xF7 && msg instanceof SysexMessage) {
                // continuation chunk of a long SysEx
                if (i.sysexBuf == null) return;
                byte[] nb = new byte[i.sysexBuf.length + b.length - 1];
                System.arraycopy(i.sysexBuf, 0, nb, 0, i.sysexBuf.length);
                System.arraycopy(b, 1, nb, i.sysexBuf.length, b.length - 1);
                i.sysexBuf = nb;
                if ((nb[nb.length - 1] & 0xFF) == 0xF7) finishSysex();
            } else if (status >= 0xF8) {
                // real-time (clock, active sensing): ignore
            } else {
                i.queue.offer(b);
            }
        }
        void finishSysex() {
            byte[] s = i.sysexBuf;
            i.sysexBuf = null;
            if (isIdentityReply(s)) {
                handleIdentityReply(i, s);
                return;
            }
            if (TRACE) trace("in sysex " + hex(s));
            i.queue.offer(s);
        }
    }

    static boolean isIdentityReply(byte[] s) {
        return s.length > 15 && (s[1] & 0xFF) == 0x7E && s[3] == 0x06 && s[4] == 0x02;
    }

    static void handleIdentityReply(Inst i, byte[] s) {
        trace("identity reply " + hex(s));
        if (s[5] != 0x00 || s[6] != 0x01 || s[7] != 0x0C) return; // not Line 6
        int fl = s[8] & 0xFF, fm = s[9] & 0xFF, ml = s[10] & 0xFF, mm = s[11] & 0xFF;
        Detected d = new Detected();
        if (fl == 0 && (fm == 0 || fm == 0x40)) d.id = ((mm << 8) & 0xFF00) | ml;
        else d.id = ((fm << 24) & 0xFF000000) | ((fl << 16) & 0xFF0000) | ml;
        int v12 = s[12] & 0xFF, v13 = s[13] & 0xFF, v14 = s[14] & 0xFF, v15 = s[15] & 0xFF;
        if (v13 > 0x2F && v14 > 0x2F && v15 > 0x2F) {
            d.version = packVersion((v13 - 0x30) & 0xFF, (v14 - 0x30) & 0xFF, (v15 - 0x30) & 0xFF, 0, (byte) v12);
        } else {
            int c = (v12 != 0 && v12 <= 0x40) ? v12 + 0x60 : v12;
            d.version = packVersion(v13, v14, v15, 0, (byte) c);
        }
        d.channel = s[2] & 0xFF;
        trace("detected id=0x" + Integer.toHexString(d.id) + " version=0x" + Integer.toHexString(d.version));
        for (Detected x : i.detected) if (x.id == d.id) return;
        i.detected.add(d);
    }

    /** Same packing as the native L6Version::SetVersionNum(uchar,uchar,uchar,uchar,char). */
    static int packVersion(int a, int b, int c, int d, byte ch) {
        int v = (a << 24) | (b << 20) | (c << 16) | (d << 8);
        int x = ch;
        if (x > 0x40 && x <= 0x5A) x += 0x20;
        if (!(x > 0x60 && x <= 0x7A)) x = 0;
        return v | (x & 0xFF);
    }

    // ---- device detection -----------------------------------------------

    static final byte[] INQUIRY = { (byte) 0xF0, 0x7E, 0x7F, 0x06, 0x01, (byte) 0xF7 };

    public static int[] L6MIDIJava_native_GetDetectedDeviceIDs(Object self, int h, int timeoutMs) {
        Inst i = inst(h);
        if (i == null || i.out == null) return new int[0];
        i.detected.clear();
        i.current = -1;
        sendSysexRaw(i, INQUIRY);
        // USB-MIDI adapters add latency, so wait at least 300 ms, and stop
        // shortly after the first reply has arrived.
        long wait = Math.max(timeoutMs, 300);
        long end = System.currentTimeMillis() + wait;
        long firstSeen = -1;
        while (System.currentTimeMillis() < end) {
            if (!i.detected.isEmpty() && firstSeen < 0) firstSeen = System.currentTimeMillis();
            if (firstSeen > 0 && System.currentTimeMillis() - firstSeen > 60) break;
            sleep(5);
        }
        int[] ids = new int[i.detected.size()];
        for (int k = 0; k < ids.length; k++) ids[k] = i.detected.get(k).id;
        if (ids.length > 0) i.current = 0;
        trace("detected " + ids.length + " device(s)");
        return ids;
    }

    public static void L6MIDIJava_native_SetCurrentDevice(Object self, int h, int idx) {
        Inst i = inst(h);
        if (i != null) i.current = idx;
    }

    static Detected cur(int h) {
        Inst i = inst(h);
        if (i == null || i.current < 0 || i.current >= i.detected.size()) return null;
        return i.detected.get(i.current);
    }

    public static int L6MIDIJava_native_GetCurDeviceID(Object self, int h) {
        Detected d = cur(h);
        return d == null ? -1 : d.id;
    }

    public static int L6MIDIJava_native_GetCurDeviceVersion(Object self, int h) {
        Detected d = cur(h);
        return d == null ? -1 : d.version;
    }

    // ---- outgoing MIDI ------------------------------------------------

    public static void L6MIDIJava_native_SendCC(Object self, int h, byte cc, byte val) {
        Inst i = inst(h);
        if (i == null || i.out == null) return;
        try {
            ShortMessage m = new ShortMessage();
            m.setMessage(ShortMessage.CONTROL_CHANGE, i.channel & 0xF, cc & 0x7F, val & 0x7F);
            i.out.send(m, -1);
            wireWait(3);
        } catch (Exception e) { trace("SendCC failed: " + e); }
    }

    public static void L6MIDIJava_native_SendPC(Object self, int h, byte pc) {
        Inst i = inst(h);
        if (i == null || i.out == null) return;
        try {
            ShortMessage m = new ShortMessage();
            m.setMessage(ShortMessage.PROGRAM_CHANGE, i.channel & 0xF, pc & 0x7F, 0);
            i.out.send(m, -1);
            wireWait(2);
        } catch (Exception e) { trace("SendPC failed: " + e); }
    }

    public static void L6MIDIJava_native_SendSysex(Object self, int h, byte[] data) {
        Inst i = inst(h);
        if (i == null || i.out == null || data == null) return;
        // The buffer can hold several F0..F7 messages back to back, or only part
        // of one (the rest arrives in the next call), so parse it as a stream.
        synchronized (i) {
            for (int k = 0; k < data.length; k++) {
                int b = data[k] & 0xFF;
                if (b == 0xF0) {
                    i.outSysex.reset();
                    i.outSysex.write(b);
                    i.inOutSysex = true;
                } else if (i.inOutSysex) {
                    i.outSysex.write(b);
                    if (b == 0xF7) {
                        sendSysexRaw(i, i.outSysex.toByteArray());
                        i.outSysex.reset();
                        i.inOutSysex = false;
                    }
                }
            }
        }
    }

    static void sendSysexRaw(Inst i, byte[] msg) {
        try {
            if (TRACE) trace("out sysex " + hex(msg));
            SysexMessage m = new SysexMessage();
            m.setMessage(msg, msg.length);
            i.out.send(m, -1);
            wireWait(msg.length);
        } catch (Exception e) { trace("SendSysex failed: " + e); }
    }

    /** Pace output roughly at MIDI wire speed (320 us per byte) so cheap adapters don't drop data. */
    static void wireWait(int bytes) {
        int factor;
        switch (sendWaitMode) {
            case 0: return;
            case 2: factor = 2; break;
            case 3: factor = 4; break;
            case 4: factor = 8; break;
            default: factor = 1;
        }
        long micros = (long) bytes * 320L * factor;
        try { Thread.sleep(micros / 1000, (int) (micros % 1000) * 1000); } catch (InterruptedException e) { }
    }

    public static void L6MIDIJava_native_SetMIDIChannel(Object self, int h, int ch) {
        Inst i = inst(h);
        if (i != null) i.channel = (ch == -1) ? 0 : (ch & 0xF);
    }

    public static void L6MIDIJava_native_SetSysexChunkSize(Object self, int h, int n) { }
    public static boolean L6MIDIJava_native_SpecailCheckVariaxConnection(Object self, int h) { return false; }
    public static byte[] L6MIDIJava_TranslatePOD2SysexPatch(Object self, byte[] a, int b, int c) { return null; }
    public static byte[] L6MIDIJava_TranslateGP1PatchToXT(Object self, byte[] a) { return null; }

    // ------------------------------------------------------------------
    // L6Dbg / L6EmbeddedUtils
    // ------------------------------------------------------------------

    public static void L6Dbg_nativeDebugMessage(String s) { if (TRACE) System.err.print(s); }
    public static void L6EmbeddedUtils_nativeShutdownLauncher() { }
    public static void L6EmbeddedUtils_nativeHideSplash() { }
    public static Object L6EmbeddedUtils_nativeLoadModule(String a, String b) { return null; }

    // ------------------------------------------------------------------
    // L6PlatformUtils
    // ------------------------------------------------------------------

    static String home() { return System.getProperty("user.home"); }

    public static void L6PlatformUtils__StaticInit() { }
    public static void L6PlatformUtils__StaticDestroy() { }
    public static void L6PlatformUtils__SetCursorPosition(int x, int y) { }
    public static int L6PlatformUtils__SetCursorVisible(boolean b) { return 0; }
    public static boolean L6PlatformUtils__IsSystemFile(String p) {
        return p != null && new File(p).getName().startsWith(".");
    }
    public static String L6PlatformUtils__GetApplicationDataDirectory() {
        return new File(home(), "Library/Application Support").getPath();
    }
    public static String L6PlatformUtils__GetUserDocumentsDirectory() {
        return new File(home(), "Documents").getPath();
    }
    public static String L6PlatformUtils__GetApplicationsDirectory() { return "/Applications"; }
    public static boolean L6PlatformUtils__IsL6AppRunning() { return false; }
    public static void L6PlatformUtils__SetWindowAlwaysOnTop(java.awt.Window w, boolean b) {
        try { if (w != null) w.setAlwaysOnTop(b); } catch (Exception e) { }
    }
    public static boolean L6PlatformUtils__MoveToRecycleBin(String p) {
        File f = new File(p);
        File trash = new File(home(), ".Trash");
        File dest = new File(trash, f.getName());
        for (int n = 2; dest.exists(); n++) dest = new File(trash, f.getName() + " " + n);
        return f.renameTo(dest);
    }
    public static long L6PlatformUtils__ComputeDirectoryFingerprint(String p) {
        File[] fs = new File(p).listFiles();
        if (fs == null) return 0;
        long h = 1125899906842597L;
        Arrays.sort(fs);
        for (File f : fs) {
            h = 31 * h + f.getName().hashCode();
            h = 31 * h + f.lastModified();
            h = 31 * h + f.length();
        }
        return h;
    }
    public static String[] L6PlatformUtils__Win32EnumRegKeySubKeys(int a, String b) { return null; }
    public static String[] L6PlatformUtils__Win32EnumRegKeyValues(int a, String b) { return null; }
    public static byte[] L6PlatformUtils__Win32GetRegKeyValueBytes(int a, String b, String c) { return null; }
    public static boolean L6PlatformUtils__Win32SetRegKeyValueString(int a, String b, String c, String d) { return false; }
    public static boolean L6PlatformUtils__Win32SetRegKeyValueDWORD(int a, String b, String c, int d) { return false; }
    public static boolean L6PlatformUtils__Win32NotifyFileAssocChanged() { return false; }
    public static void L6PlatformUtils__Win32ForceWindowToFront(java.awt.Window w) { }
    public static String L6PlatformUtils__Win32GetEXEPath() { return null; }

    // ------------------------------------------------------------------

    static void sleep(long ms) { try { Thread.sleep(Math.max(ms, 0)); } catch (InterruptedException e) { } }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X ", x & 0xFF));
        return sb.toString().trim();
    }
}
