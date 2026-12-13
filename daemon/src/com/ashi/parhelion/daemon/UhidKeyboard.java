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

    RandomAccessFile raf;
    String name = "Parhelion Virtual Keyboard";
    int vendor = 0x34dc;
    int product = 0x0001;

    public void setName(String n) { this.name = n; }

    public boolean isOpen() { return raf != null; }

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
        if (raf != null) return;
        try {
            RandomAccessFile f = new RandomAccessFile(new File("/dev/uhid"), "rw");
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
            raf = null;
        }
    }

    /** 持续读走内核下发的事件，否则队列满了写入会阻塞 */
    static void startReader(final RandomAccessFile f) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[EV];
                while (true) {
                    try {
                        int n = f.read(buf);
                        if (n <= 0) break;
                        // buf[0..3] 是事件类型；读取本身就是为了清空队列
                    } catch (Throwable e) {
                        break;
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static void copy(byte[] dst, int off, String s, int max) {
        try {
            byte[] nb = s.getBytes("UTF-8");
            System.arraycopy(nb, 0, dst, off, Math.min(nb.length, max));
        } catch (Exception ignore) { }
    }

    synchronized void sendReport(byte[] rep) {
        if (raf == null) return;
        try {
            byte[] b = new byte[EV];
            put32(b, 0, T_INPUT2);
            put16(b, 4, rep.length);
            System.arraycopy(rep, 0, b, 6, rep.length);
            raf.write(b);
        } catch (Exception e) {
            Log.e("uhid: sendReport failed", e);
        }
    }

    /** 只更新修饰键状态（不发具体按键），用于“纯 Shift”按住 */
    public void setMods(int bits) {
        if (raf == null) return;
        sendReport(new byte[]{ (byte) bits, 0, 0, 0, 0, 0, 0, 0 });
    }

    /** 按下（不抬起），配合长按使用 */
    public void press(int usage, int mods) {
        if (raf == null) return;
        sendReport(new byte[]{ (byte) mods, 0, (byte) usage, 0, 0, 0, 0, 0 });
    }

    /** 抬起 */
    public void release(int usage, int mods) {
        if (raf == null) return;
        sendReport(new byte[]{ (byte) mods, 0, 0, 0, 0, 0, 0, 0 });
        try { Thread.sleep(6); } catch (Exception ignore) { }
        sendReport(new byte[8]);
    }

    /** 按下一个 usage，保持 holdMs 后抬起（键盘未挂载时不再偷偷重建，避免开关形同虚设） */
    public void tap(int usage, int mods, int holdMs) {
        if (raf == null) {
            Log.i("uhid: keyboard not mounted, key dropped");
            return;
        }
        sendReport(new byte[]{ (byte) mods, 0, (byte) usage, 0, 0, 0, 0, 0 });
        try { Thread.sleep(Math.max(8, holdMs)); } catch (Exception ignore) { }
        sendReport(new byte[]{ (byte) mods, 0, 0, 0, 0, 0, 0, 0 });
        try { Thread.sleep(6); } catch (Exception ignore) { }
        sendReport(new byte[8]);
    }

    /** 逐字符“打字”，模拟真人节奏 */
    public void type(String text, int gapMs) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int u = usageOfChar(c);
            if (u <= 0) continue;
            int shift = (Character.isUpperCase(c)) ? 0x02 : 0x00;
            if ("!?:\"<>{}|_+~@#$%^&*()".indexOf(c) >= 0) shift = 0x02;
            tap(u, shift, 22 + (int) (Math.random() * 36));
            try { Thread.sleep(Math.max(10, gapMs + (int) (Math.random() * 40))); } catch (Exception ignore) { }
        }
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
