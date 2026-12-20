package com.ashi.parhelion.daemon;

import java.io.File;
import java.io.RandomAccessFile;

/**
 * UHID 虚拟键盘。以 shell(uid 2000) 身份运行，直接写 /dev/uhid，
 * 在内核注册一个真实 HID 键盘设备，游戏侧看到的是物理键盘而非注入事件。
 */
public class UhidKeyboard {
    static final int EV = 4376;          // sizeof(struct uhid_event)
    static final int T_DESTROY = 1;
    static final int T_CREATE2 = 11;
    static final int T_INPUT2 = 12;

    // 标准 8 字节键盘报告： byte0=修饰键 bitmap, byte1=保留, byte2..7=6 个按键 usage
    static final int[] DESC = {
        0x05, 0x01, 0x09, 0x06, 0xA1, 0x01,
        0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7,
        0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
        0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
        0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
        0xC0
    };

    volatile RandomAccessFile raf;
    volatile int ufd = -1;
    String name = "Parhelion Virtual Keyboard";
    int vendor = 0x34dc;
    int product = 0x0001;

    public boolean isOpen() { return ufd >= 0 || raf != null; }

    public String mode() {
        return ufd >= 0 ? "uinput" : (raf != null ? "uhid" : "off");
    }

    static void put32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    static void put16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }

    public synchronized void create() {
        if (isOpen()) return;
        // 优先使用 uinput：部分 Android 机型没有可用的 uhid 内核驱动。
        if (UinputNative.loaded) {
            int fd = UinputNative.nativeOpen("/dev/uinput", name, vendor, product);
            if (fd >= 0) {
                ufd = fd;
                Log.i("uinput: created \"" + name + "\" fd=" + fd);
                return;
            }
            Log.i("uinput: open failed result=" + fd);
        } else {
            Log.i("uinput: unavailable " + UinputNative.loadError);
        }
        // 没有 uinput 时回退旧 uhid；但 /dev/uhid 必须是字符设备，
        // 普通文件写入成功不代表内核创建了键盘。
        if (!isCharDevice("/dev/uhid")) {
            Log.i("uhid: unavailable (not a character device)");
            return;
        }
        RandomAccessFile f = null;
        try {
            f = new RandomAccessFile(new File("/dev/uhid"), "rw");
            byte[] b = new byte[EV];
            put32(b, 0, T_CREATE2);
            copy(b, 4, name, 127);
            copy(b, 132, "parhelion/0", 63);
            copy(b, 196, "parhelion-kb", 63);
            put16(b, 260, DESC.length);   // rd_size
            put16(b, 262, 3);             // BUS_USB
            put32(b, 264, vendor);
            put32(b, 268, product);
            put32(b, 272, 0x0100);        // version 1.0
            put32(b, 276, 0);             // country
            for (int i = 0; i < DESC.length; i++) b[280 + i] = (byte) DESC[i];
            f.write(b);
            raf = f;
            startReader(f);
            Log.i("uhid: created \"" + name + "\" vid=0x" + Integer.toHexString(vendor));
        } catch (Exception e) {
            Log.e("uhid: create failed", e);
            try { raf.close(); } catch (Exception ignore) { }
            try { if (f != null) f.close(); } catch (Exception ignore) { }
            raf = null;
        }
    }

    /** 持续读走内核下发的事件，否则队列满了写入会阻塞 */
    void startReader(final RandomAccessFile f) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[EV];
                try {
                    while (raf == f) {
                        int n = f.read(buf);
                        if (n <= 0) break;
                    }
                } catch (Throwable ignore) {
                }
                // 部分设备上 /dev/uhid 的读线程会立即返回，但写句柄仍然可用。
                // 不能仅因为读线程退出就卸载；真正的写失败由 sendReport() 处理。
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static boolean isCharDevice(String path) {
        try {
            android.system.StructStat st = android.system.Os.stat(path);
            return ((st.st_mode & 0170000) == 0020000);
        } catch (Throwable t) {
            return false;
        }
    }

    /** HID Keyboard/Keypad usage → Linux input-event KEY_* code（uinput 需要）。 */
    static int linuxKeycode(int usage) {
        switch (usage) {
            case 0x04: return 30;   // a
            case 0x05: return 48;   // b
            case 0x06: return 46;   // c
            case 0x07: return 32;   // d
            case 0x08: return 18;   // e
            case 0x09: return 33;   // f
            case 0x0A: return 34;   // g
            case 0x0B: return 35;   // h
            case 0x0C: return 23;   // i
            case 0x0D: return 36;   // j
            case 0x0E: return 37;   // k
            case 0x0F: return 38;   // l
            case 0x10: return 50;   // m
            case 0x11: return 49;   // n
            case 0x12: return 24;   // o
            case 0x13: return 25;   // p
            case 0x14: return 16;   // q
            case 0x15: return 19;   // r
            case 0x16: return 31;   // s
            case 0x17: return 20;   // t
            case 0x18: return 22;   // u
            case 0x19: return 47;   // v
            case 0x1A: return 17;   // w
            case 0x1B: return 45;   // x
            case 0x1C: return 21;   // y
            case 0x1D: return 44;   // z
            case 0x1E: return 2;    // 1
            case 0x1F: return 3;    // 2
            case 0x20: return 4;    // 3
            case 0x21: return 5;    // 4
            case 0x22: return 6;    // 5
            case 0x23: return 7;    // 6
            case 0x24: return 8;    // 7
            case 0x25: return 9;    // 8
            case 0x26: return 10;   // 9
            case 0x27: return 11;   // 0
            case 0x28: return 28;   // enter
            case 0x29: return 1;    // esc
            case 0x2A: return 14;   // backspace
            case 0x2B: return 15;   // tab
            case 0x2C: return 57;   // space
            case 0x2D: return 12;   // -
            case 0x2E: return 13;   // =
            case 0x2F: return 26;   // [
            case 0x30: return 27;   // ]
            case 0x31: return 43;   // backslash
            case 0x33: return 39;   // ;
            case 0x34: return 40;   // '
            case 0x35: return 41;   // `
            case 0x36: return 51;   // ,
            case 0x37: return 52;   // .
            case 0x38: return 53;   // /
            case 0x4C: return 111;  // delete
            case 0x4F: return 106;  // right
            case 0x50: return 105;  // left
            case 0x51: return 108;  // down
            case 0x52: return 103;  // up
            case 0xE0: return 29;   // left ctrl
            case 0xE1: return 42;   // left shift
            case 0xE2: return 56;   // left alt
            case 0xE3: return 125;  // left meta
            case 0xE4: return 97;   // right ctrl
            case 0xE5: return 54;   // right shift
            case 0xE6: return 100;  // right alt
            case 0xE7: return 126;  // right meta
            default: return -1;
        }
    }

    static void copy(byte[] dst, int off, String s, int max) {
        try {
            byte[] nb = s.getBytes("UTF-8");
            System.arraycopy(nb, 0, dst, off, Math.min(nb.length, max));
        } catch (Exception ignore) { }
    }

    synchronized boolean sendReport(byte[] rep) {
        RandomAccessFile f = raf;
        if (f == null) return false;
        try {
            byte[] b = new byte[EV];
            put32(b, 0, T_INPUT2);
            put16(b, 4, rep.length);
            System.arraycopy(rep, 0, b, 6, rep.length);
            f.write(b);
            return true;
        } catch (Exception e) {
            Log.e("uhid: sendReport failed", e);
            try { f.close(); } catch (Throwable ignore) { }
            if (raf == f) raf = null;
            return false;
        }
    }

    /** 按下一个 usage，保持 holdMs 后抬起（键盘未挂载时不再偷偷重建，避免开关形同虚设） */
    public boolean tap(int usage, int mods, int holdMs) {
        if (ufd >= 0) {
            int kc = linuxKeycode(usage);
            if (kc <= 0) {
                Log.i("uinput: unmapped usage=0x" + Integer.toHexString(usage));
                return false;
            }
            boolean ok = UinputNative.nativeTap(ufd, kc, holdMs);
            if (!ok) Log.i("uinput: tap failed key=" + kc);
            return ok;
        }
        if (raf == null) {
            Log.i("uhid: keyboard not mounted, key dropped");
            return false;
        }
        if (!sendReport(new byte[]{ (byte) mods, 0, (byte) usage, 0, 0, 0, 0, 0 })) return false;
        try { Thread.sleep(Math.max(8, holdMs)); } catch (Exception ignore) { }
        boolean released = sendReport(new byte[]{ (byte) mods, 0, 0, 0, 0, 0, 0, 0 });
        try { Thread.sleep(6); } catch (Exception ignore) { }
        boolean cleared = sendReport(new byte[8]);
        return released && cleared;
    }

    public static int usageOf(String token) {
        if (token == null || token.isEmpty()) return -1;
        String t = token.toLowerCase();
        if (t.equals("enter") || t.equals("return")) return 0x28;
        if (t.equals("esc") || t.equals("escape")) return 0x29;
        if (t.equals("tab")) return 0x2B;
        if (t.equals("space")) return 0x2C;
        if (t.equals("backspace")) return 0x2A;
        if (t.equals("up")) return 0x52;
        if (t.equals("down")) return 0x51;
        if (t.equals("left")) return 0x50;
        if (t.equals("right")) return 0x4F;
        if (t.equals("del") || t.equals("delete")) return 0x4C;
        if (t.equals("shift") || t.equals("lshift")) return 0xE1;
        if (t.equals("rshift")) return 0xE5;
        if (t.equals("ctrl") || t.equals("lctrl")) return 0xE0;
        if (t.equals("rctrl")) return 0xE4;
        if (t.equals("alt") || t.equals("lalt")) return 0xE2;
        if (t.equals("ralt")) return 0xE6;
        if (t.equals("win") || t.equals("gui")) return 0xE3;
        if (t.startsWith("0x")) { try { return Integer.parseInt(t.substring(2), 16); } catch (Exception e) { return -1; } }
        if (t.length() == 1) return usageOfChar(t.charAt(0));
        return -1;
    }

    public static int usageOfChar(char c) {
        if (c >= 'a' && c <= 'z') return 0x04 + (c - 'a');
        if (c >= 'A' && c <= 'Z') return 0x04 + (c - 'A');
        if (c >= '1' && c <= '9') return 0x1E + (c - '1');
        if (c == '0') return 0x27;
        switch (c) {
            case '\n': return 0x28;
            case '\t': return 0x2B;
            case ' ': return 0x2C;
            case '-': return 0x2D;
            case '=': return 0x2E;
            case '[': return 0x2F;
            case ']': return 0x30;
            case '\\': return 0x31;
            case ';': return 0x33;
            case '\'': return 0x34;
            case '`': return 0x35;
            case ',': return 0x36;
            case '.': return 0x37;
            case '/': return 0x38;
            case '!': return 0x1E;
            case '@': return 0x1F;
            case '#': return 0x20;
            case '$': return 0x21;
            case '%': return 0x22;
            case '^': return 0x23;
            case '&': return 0x24;
            case '*': return 0x25;
            case '(': return 0x26;
            case ')': return 0x27;
            case '_': return 0x2D;
            case '+': return 0x2E;
            case '{': return 0x2F;
            case '}': return 0x30;
            case '|': return 0x31;
            case ':': return 0x33;
            case '\"': return 0x34;
            case '~': return 0x35;
            case '<': return 0x36;
            case '>': return 0x37;
            case '?': return 0x38;
            default: return -1;
        }
    }

    public synchronized void destroy() {
        if (ufd >= 0) {
            UinputNative.nativeDestroy(ufd);
            ufd = -1;
            Log.i("uinput: destroyed");
            return;
        }
        if (raf == null) return;
        try {
            byte[] b = new byte[EV];
            put32(b, 0, T_DESTROY);
            raf.write(b);
        } catch (Exception ignore) { }
        try { raf.close(); } catch (Exception ignore) { }
        raf = null;
        Log.i("uhid: destroyed");
    }
}
