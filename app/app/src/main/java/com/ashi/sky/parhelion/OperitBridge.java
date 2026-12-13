package com.ashi.sky.parhelion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URLEncoder;

/**
 * 与 Operit 的「外部对话接口」对接（QQ bot 那套）：
 *   发：广播 com.ai.assistance.operit.EXTERNAL_CHAT
 *   收：广播 com.ai.assistance.operit.EXTERNAL_CHAT_RESULT
 *
 * 收到的 AI 回复直接丢给 daemon /say，让游戏里的角色说出来。
 */
public class OperitBridge extends BroadcastReceiver {

    static final String TAG = "PhOperit";
    static final String ACTION_REQ = "com.ai.assistance.operit.EXTERNAL_CHAT";
    static final String ACTION_RES = "com.ai.assistance.operit.EXTERNAL_CHAT_RESULT";
    static final String OPERIT_PKG = "com.ai.assistance.operit";
    static final String BASE = "http://127.0.0.1:47100";
    static String lastRid = null;
    static long lastRidAt = 0;

    /** 把一条游戏消息交给 Operit 的 AI（可绑定固定窗口） */
    public static String ask(final Context ctx, final String text) {
        final String rid = "ph-" + System.currentTimeMillis();
        new Thread(() -> {
            try {
                android.content.SharedPreferences sp =
                        ctx.getSharedPreferences("ph", android.content.Context.MODE_PRIVATE);
                String chatId = sp.getString("op_chat_id", "");
                String group = sp.getString("op_group", "");

                Intent i = new Intent(ACTION_REQ);
                i.setPackage(OPERIT_PKG);
                i.putExtra("request_id", rid);
                String prompt = sp.getString("op_prompt", "").trim();
                String keyTpl = sp.getString("prompt_key", "\uff08\u52a8\u4f5c\u6307\u4ee4\uff1a{name}\uff09");
                StringBuilder extra = new StringBuilder();
                java.util.regex.Matcher km = java.util.regex.Pattern
                        .compile("\\[\\s*[kK][eE][yY]\\s*[：:]\\s*([^\\]\\s]+)\\s*\\]")
                        .matcher(text);
                while (km.find()) {
                    extra.append("\n").append(keyTpl.replace("{name}", km.group(1)));
                }
                StringBuilder msg = new StringBuilder();
                if (!prompt.isEmpty()) msg.append(prompt).append("\n");
                msg.append(text).append(extra);
                i.putExtra("message", msg.toString());
                i.putExtra("show_floating", false);
                i.putExtra("return_tool_status", false);
                i.putExtra("initial_mode", "WINDOW");
                i.putExtra("reply_package", ctx.getPackageName());
                i.putExtra("reply_action", ACTION_RES);
                // 固定窗口：有 chat_id 就钉死，没有就用 group 自动归组
                if (chatId != null && !chatId.trim().isEmpty()) {
                    i.putExtra("chat_id", chatId.trim());
                    i.putExtra("create_if_none", false);
                    i.putExtra("create_new_chat", false);
                } else if (group != null && !group.trim().isEmpty()) {
                    i.putExtra("group", group.trim());
                    i.putExtra("create_if_none", true);
                    i.putExtra("create_new_chat", false);
                } else {
                    i.putExtra("create_if_none", false);
                    i.putExtra("create_new_chat", false);
                }
                ctx.sendBroadcast(i);
                log(ctx, "SEND rid=" + rid + " chatId=[" + chatId + "] group=[" + group
                        + "] reply_action=" + ACTION_RES + " text=" + text);
                Log.i(TAG, "sent EXTERNAL_CHAT rid=" + rid);
            } catch (Throwable t) {
                Log.e(TAG, "ask failed", t);
            }
        }).start();
        return rid;
    }

    static File logFile(Context ctx) {
        File d = ctx.getExternalFilesDir(null);
        if (d == null) d = ctx.getFilesDir();
        if (!d.exists()) d.mkdirs();
        return new File(d, "bridge.log");
    }

    static void log(Context ctx, String s) {
        try {
            FileOutputStream fo = new FileOutputStream(logFile(ctx), true);
            fo.write((System.currentTimeMillis() / 1000 + " " + s + "\n").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    /** 去掉 Operit 塞在回复里的元数据：<meta> base64、summary、长 base64 串等 */
    static String sanitize(String r) {
        if (r == null) return "";
        r = r.replaceAll("(?is)<meta[^>]*>.*?</meta>", " ");
        r = r.replaceAll("(?is)<summary[^>]*>.*?</summary>", " ");
        r = r.replaceAll("(?is)<analysis[^>]*>.*?</analysis>", " ");
        r = r.replaceAll("(?is)<tool[^>]*>.*?</tool>", " ");
        r = r.replaceAll("(?is)<think[^>]*>.*?</think>", " ");
        r = r.replaceAll("(?is)<thinking[^>]*>.*?</thinking>", " ");
        // 任何超长无空白串（base64 / 二进制转 base64）直接丢掉
        r = r.replaceAll("[A-Za-z0-9+/]{60,}={0,2}", " ");
        int m = r.lastIndexOf("</meta>");
        if (m >= 0) r = r.substring(m + 7);
        r = r.replaceAll("[ \\t]{2,}", " ");
        r = r.replaceAll("\\n{3,}", "\n\n").trim();
        // 硬上限：光遇一条消息几十字，绝不整段灌进去
        if (r.length() > 400) r = r.substring(0, 400);
        return r;
    }

    static String dump(Intent i) {
        StringBuilder sb = new StringBuilder();
        android.os.Bundle b = i.getExtras();
        if (b != null) {
            for (String k : b.keySet()) {
                Object v = b.get(k);
                sb.append(k).append("=").append(v).append("; ");
            }
        }
        return sb.toString();
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        final Context app = ctx.getApplicationContext();
        final Intent it = new Intent(intent);
        log(app, "RECV action=" + intent.getAction() + " extras=" + dump(intent));
        new Thread(new Runnable() { public void run() { handle(app, it); } }).start();
    }
    private void handle(Context ctx, Intent intent) {
        try {
            String act = intent.getAction();
            log(ctx, "RECV action=" + act + " extras=" + dump(intent));
            if (!ACTION_RES.equals(act)) return;
            String rid = intent.getStringExtra("request_id");
            if (rid != null && rid.equals(lastRid) && System.currentTimeMillis() - lastRidAt < 10000) {
                log(ctx, "DUP skip rid=" + rid);
                return;
            }
            lastRid = rid;
            lastRidAt = System.currentTimeMillis();

            String reply = intent.getStringExtra("ai_response");
            if (reply == null) reply = intent.getStringExtra("reply_message");
            if (reply == null) reply = intent.getStringExtra("answer");
            String chatId = intent.getStringExtra("chat_id");
            if (chatId != null && !chatId.trim().isEmpty()) {
                // 只另存记录，绝不覆盖用户手填的固定窗口
                ctx.getSharedPreferences("ph", Context.MODE_PRIVATE).edit()
                        .putString("op_chat_id_last", chatId.trim()).apply();
            }
            Net.onReply(rid);
            boolean ok = intent.getBooleanExtra("success", false);
            String err = intent.getStringExtra("error");
            Log.i(TAG, "result rid=" + rid + " ok=" + ok + " chatId=" + chatId
                    + " reply=" + reply + " err=" + err);
            if (reply == null || reply.trim().isEmpty()) return;
            // strip reasoning blocks that Operit may include
            int a1 = reply.lastIndexOf("</think>");
            if (a1 >= 0) reply = reply.substring(a1 + 8);
            int a2 = reply.lastIndexOf("</thinking>");
            if (a2 >= 0) reply = reply.substring(a2 + 11);
            reply = sanitize(reply);
            reply = reply.trim();
            if (reply.isEmpty()) return;

            // 留档，方便排查
            try {
                File d = new File("/sdcard/Android/data/com.ashi.sky.parhelion/files/chat");
                d.mkdirs();
                FileOutputStream fo = new FileOutputStream(new File(d, "operit_reply.txt"));
                fo.write(reply.getBytes("UTF-8"));
                fo.close();
            } catch (Throwable ignore) {
            }

            // 交给 daemon 的发送队列（分句 + 节奏 + 空闲关框）
            String u = BASE + "/speak?t=" + android.net.Uri.encode(reply.trim())
                    + "&pc=" + ctx.getSharedPreferences("ph", Context.MODE_PRIVATE).getInt("sp_pc", 250)
                    + "&keepq=" + (ctx.getSharedPreferences("ph", Context.MODE_PRIVATE).getBoolean("sp_keepq", true) ? 1 : 0)
                    + "&strip=" + (ctx.getSharedPreferences("ph", Context.MODE_PRIVATE).getBoolean("sp_strip", false) ? 1 : 0);
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
            c.setConnectTimeout(1000);
            c.setReadTimeout(30000);
            int code = c.getResponseCode();
            java.io.InputStream is = (code == 200) ? c.getInputStream() : c.getErrorStream();
            StringBuilder rb = new StringBuilder();
            if (is != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
                String ln;
                while ((ln = br.readLine()) != null) rb.append(ln);
                br.close();
            }
            c.disconnect();
            // 落盘 /say 的返回值，出问题直接看这个文件
            try {
                File d = new File("/sdcard/Android/data/com.ashi.sky.parhelion/files/chat");
                d.mkdirs();
                FileOutputStream fo = new FileOutputStream(new File(d, "operit_say.log"), true);
                fo.write((System.currentTimeMillis() / 1000 + " code=" + code + " " + rb + "\n").getBytes("UTF-8"));
                fo.close();
            } catch (Throwable ignore) {
            }
        } catch (Throwable t) {
            Log.e(TAG, "onReceive failed", t);
        }
    }
}