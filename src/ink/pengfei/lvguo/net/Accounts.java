package ink.pengfei.lvguo.net;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.core.CoreBridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 电视上保存的多个红果账号（一家人共用一台电视，各自扫码，之后一键切换）。
 *
 * 核心只认数据目录里的一份登录（session.json）和一份本地库（library.json），所以每个账号把这几份文件
 * 原样另存到 accounts/&lt;id&gt;/。切换不调用退出（退出会让服务端作废登录）：记下要切到哪个号后重启进程，
 * 在 App 启动、核心初始化之前把当前号的文件存回它的目录、再把目标号的文件换进来。
 * 文件只做字节拷贝，密钥仍是数据目录里那一份，换回原位置就能被核心解开。
 */
public final class Accounts {
    private Accounts() {}

    private static final String TAG = "Accounts";
    public static final int MAX = 5;

    private static final String KEY_LIST = "acct_vault";
    private static final String KEY_ACTIVE = "acct_active";
    private static final String KEY_PENDING = "acct_pending";
    private static final String KEY_PENDING_NOSAVE = "acct_pending_nosave";
    private static final String KEY_SWITCHED_NAME = "acct_switched_name";
    public static final String KEY_ASK_ON_START = "acct_ask_on_start";

    private static final String[] FILES = {"session.json", "session.json.bak", "library.json"};
    private static final String[] SESSION_FILES = {"session.json", "session.json.bak"};

    /** 本次进程启动时刚完成一次切换（开机询问就不再弹）。 */
    private static volatile boolean switchedThisLaunch;
    /** 正在「添加账号」：扫码前当前号的 id（游客为空串）；null = 没在添加。 */
    private static volatile String addingFrom;

    public static final class Entry {
        public String id = "", uid = "", name = "", avatar = "";
        public boolean expired;
        JSONObject profile = new JSONObject();

        public String displayName() { return name == null || name.isEmpty() ? "红果用户" : name; }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id).put("uid", uid).put("name", name).put("avatar", avatar)
                        .put("expired", expired).put("profile", profile);
            } catch (Exception ignored) {}
            return o;
        }

        static Entry from(JSONObject o) {
            Entry e = new Entry();
            e.id = o.optString("id");
            e.uid = o.optString("uid");
            e.name = o.optString("name");
            e.avatar = o.optString("avatar");
            e.expired = o.optBoolean("expired");
            JSONObject p = o.optJSONObject("profile");
            e.profile = p != null ? p : new JSONObject();
            return e;
        }

        void apply(Session.Profile p) {
            if (p == null) return;
            if (p.uid != null && !p.uid.isEmpty()) uid = p.uid;
            if (p.name != null && !p.name.isEmpty()) name = p.name;
            if (p.avatar != null && !p.avatar.isEmpty()) avatar = p.avatar;
            profile = p.toJson();
        }
    }

    // ------------------------------------------------------------ 列表

    private static SharedPreferences prefs() { return App.prefs(); }

    public static synchronized List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs().getString(KEY_LIST, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !o.optString("id").isEmpty()) out.add(Entry.from(o));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static void save(List<Entry> list) {
        JSONArray a = new JSONArray();
        for (Entry e : list) a.put(e.toJson());
        prefs().edit().putString(KEY_LIST, a.toString()).commit();
    }

    public static synchronized String activeId() { return prefs().getString(KEY_ACTIVE, ""); }

    public static synchronized boolean full() { return list().size() >= MAX; }

    /** 当前登录的号是否已登记在已存账号里（没登记时添加新号会把它的登录覆盖掉）。 */
    public static synchronized boolean currentSaved() { return find(list(), activeId()) != null; }

    private static Entry find(List<Entry> list, String id) {
        if (id == null || id.isEmpty()) return null;
        for (Entry e : list) if (id.equals(e.id)) return e;
        return null;
    }

    private static Entry findUid(List<Entry> list, String uid) {
        if (uid == null || uid.isEmpty()) return null;
        for (Entry e : list) if (uid.equals(e.uid)) return e;
        return null;
    }

    private static String newId() { return "a" + Long.toString(System.currentTimeMillis(), 36); }

    private static File dir(Context c, String id) { return new File(new File(c.getFilesDir(), "accounts"), id); }

    // ------------------------------------------------------------ 登录态回调

    /** 核心确认已登录且拿到了账号资料：登记 / 更新当前号（添加账号流程由 finishAdd 自己处理）。 */
    static synchronized void noteLoggedIn(Session.Profile p) {
        if (addingFrom != null || p == null || p.uid == null || p.uid.isEmpty()) return;
        List<Entry> list = list();
        String active = activeId();
        Entry cur = find(list, active);
        if (cur != null && (cur.uid.isEmpty() || cur.uid.equals(p.uid))) {
            cur.apply(p); cur.expired = false; save(list);
            return;
        }
        Entry e = findUid(list, p.uid);
        if (e == null) { e = new Entry(); e.id = newId(); list.add(e); }
        e.apply(p); e.expired = false;
        save(list);
        prefs().edit().putString(KEY_ACTIVE, e.id).commit();
    }

    /** 当前号被服务端判定登录失效：只给这个号打上「已过期」，其他号不受影响。 */
    static synchronized void markActiveExpired() {
        List<Entry> list = list();
        Entry cur = find(list, activeId());
        if (cur == null || cur.expired) return;
        cur.expired = true;
        save(list);
    }

    /** 当前号真正退出（服务端作废）后：从已存账号里去掉。 */
    static synchronized void forgetActive() {
        String active = activeId();
        List<Entry> list = list();
        Entry cur = find(list, active);
        if (cur != null) { list.remove(cur); save(list); deleteDir(dir(App.ctx(), active)); }
        prefs().edit().remove(KEY_ACTIVE).commit();
    }

    /** 移除一个非当前账号：删掉它另存的登录文件，这台电视上就不再保留它的登录。 */
    public static synchronized void removeSaved(String id) {
        if (id == null || id.isEmpty() || id.equals(activeId())) return;
        List<Entry> list = list();
        Entry e = find(list, id);
        if (e == null) return;
        list.remove(e);
        save(list);
        deleteDir(dir(App.ctx(), id));
    }

    // ------------------------------------------------------------ 添加账号

    /** 打开扫码页前：把当前号的文件另存一份，扫新号时核心会覆盖数据目录里的登录。 */
    public static synchronized void beginAdd() {
        String active = activeId();
        if (!active.isEmpty() && find(list(), active) != null) copyFiles(App.ctx().getFilesDir(), dir(App.ctx(), active), FILES);
        addingFrom = active;
    }

    public static boolean adding() { return addingFrom != null; }

    public static void cancelAdd() { addingFrom = null; }

    /**
     * 新号扫码成功后（后台线程调用）：登记新号；如果原来已有登录的号，就以「切到新号」的方式重启，
     * 原来那个号的文件已在 beginAdd 时存好，不会被新号覆盖。
     * @return true = 已安排重启，调用方不必再做别的
     */
    public static boolean finishAdd(Activity host) {
        String from;
        synchronized (Accounts.class) { from = addingFrom; addingFrom = null; }
        if (from == null) return false;
        Session.Profile p = null;
        try {
            JSONObject me = CoreBridge.call("me", null);
            if (me.optBoolean("loggedIn")) p = Session.Profile.from(me.optJSONObject("profile"));
        } catch (Exception e) {
            Log.w(TAG, "me after add failed: " + e.getMessage());
        }
        synchronized (Accounts.class) {
            List<Entry> list = list();
            if (p == null || p.uid == null || p.uid.isEmpty()) {
                // 认不出是哪个号：回到原来的号，免得把新登录记到旧号名下
                if (from.isEmpty() || find(list, from) == null) return false;
                prefs().edit().putString(KEY_PENDING, from).putBoolean(KEY_PENDING_NOSAVE, true).commit();
                restart(host);
                return true;
            }
            Entry e = findUid(list, p.uid);
            boolean created = e == null;
            if (created && list.size() >= MAX && !from.isEmpty() && find(list, from) != null) {
                // 已存满：不再新增，回到原来的号
                prefs().edit().putString(KEY_PENDING, from).putBoolean(KEY_PENDING_NOSAVE, true).commit();
                restart(host);
                return true;
            }
            if (created) { e = new Entry(); e.id = newId(); list.add(e); }
            e.apply(p); e.expired = false;
            save(list);
            if (from.isEmpty() || find(list, from) == null || e.id.equals(from)) {
                prefs().edit().putString(KEY_ACTIVE, e.id).commit();
                return false;
            }
            Context c = App.ctx();
            File target = dir(c, e.id);
            copyFiles(c.getFilesDir(), target, SESSION_FILES);
            if (created) new File(target, "library.json").delete();   // 新号不带上一个号的本地进度
            prefs().edit().putString(KEY_ACTIVE, from)
                    .putString(KEY_PENDING, e.id).putBoolean(KEY_PENDING_NOSAVE, true).commit();
        }
        restart(host);
        return true;
    }

    // ------------------------------------------------------------ 切换

    /** 切到另一个已存账号：记下目标后重启，换文件在下次启动、核心初始化前完成。 */
    public static void switchTo(Activity host, String id) {
        synchronized (Accounts.class) {
            if (id == null || id.isEmpty() || id.equals(activeId()) || find(list(), id) == null) return;
            prefs().edit().putString(KEY_PENDING, id).putBoolean(KEY_PENDING_NOSAVE, false).commit();
        }
        restart(host);
    }

    /** App.onCreate 里、CoreBridge.init 之前调用：执行待切换。此时核心还没加载，换文件是安全的。 */
    public static void applyPending(Context c, SharedPreferences sp) {
        String pending = sp.getString(KEY_PENDING, "");
        if (pending.isEmpty()) return;
        boolean noSave = sp.getBoolean(KEY_PENDING_NOSAVE, false);
        sp.edit().remove(KEY_PENDING).remove(KEY_PENDING_NOSAVE).commit();
        try {
            List<Entry> list = new ArrayList<>();
            JSONArray a = new JSONArray(sp.getString(KEY_LIST, "[]"));
            for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null) list.add(Entry.from(o)); }
            Entry target = find(list, pending);
            File td = dir(c, pending);
            if (target == null || !new File(td, "session.json").exists()) return;
            String active = sp.getString(KEY_ACTIVE, "");
            if (pending.equals(active)) return;
            File data = c.getFilesDir();
            if (!noSave && !active.isEmpty() && find(list, active) != null) copyFiles(data, dir(c, active), FILES);
            copyFiles(td, data, FILES);
            sp.edit().putString(KEY_ACTIVE, pending)
                    .putBoolean(Session.KEY_LOGGED_IN, true)
                    .putBoolean(Session.KEY_EXPIRED, false)
                    .putString(Session.KEY_PROFILE, target.profile.toString())
                    .putString(KEY_SWITCHED_NAME, target.displayName())
                    .commit();
            switchedThisLaunch = true;
        } catch (Throwable t) {
            Log.w(TAG, "switch failed", t);
        }
    }

    public static boolean switchedThisLaunch() { return switchedThisLaunch; }

    /** 切换后首次进入主界面时提示一次「已切换到 xx」。 */
    public static String takeSwitchedName() {
        String n = prefs().getString(KEY_SWITCHED_NAME, "");
        if (!n.isEmpty()) prefs().edit().remove(KEY_SWITCHED_NAME).apply();
        return n;
    }

    public static boolean askOnStart() { return prefs().getBoolean(KEY_ASK_ON_START, false); }

    public static void setAskOnStart(boolean on) { prefs().edit().putBoolean(KEY_ASK_ON_START, on).apply(); }

    private static void restart(Activity host) {
        Runnable go = () -> {
            try {
                Intent i = host.getPackageManager().getLaunchIntentForPackage(host.getPackageName());
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                    host.startActivity(i);
                }
                host.finishAffinity();
            } catch (Throwable ignored) {}
            android.os.Process.killProcess(android.os.Process.myPid());
        };
        host.runOnUiThread(go);
    }

    // ------------------------------------------------------------ 文件

    /** 按名字把 from 目录里的文件原样拷到 to；源文件不存在就删掉目标，避免带上别的号的数据。 */
    private static void copyFiles(File from, File to, String[] names) {
        if (!to.exists() && !to.mkdirs()) return;
        for (String n : names) {
            File src = new File(from, n), dst = new File(to, n);
            if (!src.exists()) { dst.delete(); continue; }
            File tmp = new File(to, n + ".swap");
            try (FileInputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] b = new byte[8192];
                int r;
                while ((r = in.read(b)) > 0) out.write(b, 0, r);
                out.getFD().sync();
            } catch (Exception e) {
                tmp.delete();
                Log.w(TAG, "copy " + n + " failed: " + e.getMessage());
                continue;
            }
            if (!tmp.renameTo(dst)) { dst.delete(); tmp.renameTo(dst); }
        }
    }

    private static void deleteDir(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        d.delete();
    }
}
