package ink.pengfei.lvguo.ui.page;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 关于页「关注我们」「我们的其他 App」等分组的内容，从官网拉：https://oneduo.app/about/about.json
 * 后台改了 about.json（加 App、去掉抖音、加新分组），电视下次打开关于页就显示新的，不用发版。
 * 拉不到：先用上次存下的一份，再没有就用 BUILTIN（和官网初始内容一样）。最多 1 小时拉一次。
 * 规则和抖多 / 果多手机一样：id 等于自己（guoduo-tv）的行不显示；only / hide 按 App 过滤；不认识的种类、缺字段的行不显示。
 */
public final class AboutContent {
    public static final String APP_ID = "guoduo-tv";
    static final String BASE = "https://oneduo.app/about/";
    private static final String URL_JSON = BASE + "about.json";
    private static final String PREFS = "about_content", KEY = "json_v1", AT = "fetched_at";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean loading;

    public interface Listener { void onContent(JSONObject content); }

    static final String BUILTIN = "{\"schema\":1,\"sections\":["
            + "{\"id\":\"follow\",\"title\":\"关注我们\",\"tv_footer\":\"抖音扫一扫，看教程和新功能\",\"items\":["
            + "{\"id\":\"douyin\",\"kind\":\"douyin\",\"title\":\"抖音 · 無為\",\"subtitle\":\"抖音号 102071606\",\"douyin_id\":\"102071606\","
            + "\"uid\":\"59242987601\",\"sec_uid\":\"MS4wLjABAAAAngpQC5c8sepqe-05JX9zV8agpTy34e9rOeLOLUGIWZQ\",\"qr\":\"douyin-code.png\"}]},"
            + "{\"id\":\"family\",\"title\":\"我们的其他 App\",\"items\":["
            + "{\"id\":\"yinduo\",\"kind\":\"app\",\"title\":\"音多 YinDuo\",\"subtitle\":\"音乐本无门户，多平台聚合（iPhone）\",\"icon\":\"yinduo.png\",\"url\":\"https://github.com/81199000/YinDuo\"},"
            + "{\"id\":\"douduo\",\"kind\":\"app\",\"title\":\"抖多 DouDuo\",\"subtitle\":\"第三方抖音客户端\",\"icon\":\"douduo.png\",\"url\":\"https://github.com/81199000/DouDuo\"},"
            + "{\"id\":\"guoduo\",\"kind\":\"app\",\"title\":\"果多 GuoDuo\",\"subtitle\":\"红果短剧客户端\",\"icon\":\"guoduo.png\",\"url\":\"https://github.com/81199000/GuoDuo\"},"
            + "{\"id\":\"guoduo-tv\",\"kind\":\"app\",\"title\":\"果多 TV\",\"subtitle\":\"安卓电视版\",\"icon\":\"guoduo.png\",\"url\":\"https://github.com/81199000/GuoDuo-TV\"},"
            + "{\"id\":\"oneduo\",\"kind\":\"app\",\"title\":\"一键签 OneDuo\",\"subtitle\":\"电脑一键签名装机\",\"icon\":\"oneduo.png\",\"url\":\"https://github.com/81199000/OneDuo\"},"
            + "{\"id\":\"download\",\"kind\":\"link\",\"title\":\"下载\",\"subtitle\":\"oneduo.app\",\"icon\":\"oneduo.png\",\"url\":\"https://oneduo.app\"}]}]}";

    private AboutContent() {}

    /** 缓存里的一份；没有或坏了就用内置的。 */
    public static JSONObject cached(Context c) {
        String s = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null);
        JSONObject j = parse(s);
        return j != null ? j : parse(BUILTIN);
    }

    /** 后台拉官网；拉到新的（且有内容）就存起来，在主线程回调。1 小时内拉过就不拉。 */
    public static void refresh(Context c, Listener l) {
        final Context app = c.getApplicationContext();
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (loading || System.currentTimeMillis() - p.getLong(AT, 0) < 3600_000L) return;
        loading = true;
        new Thread(() -> {
            try {
                String body = get(URL_JSON + "?t=" + (System.currentTimeMillis() / 60000));
                p.edit().putLong(AT, System.currentTimeMillis()).apply();
                JSONObject j = parse(body);
                // 网上那份是空的（比如写错删光了）就不覆盖，保留原来能用的
                if (j == null) return;
                if (body.equals(p.getString(KEY, null))) return;
                p.edit().putString(KEY, body).apply();
                MAIN.post(() -> l.onContent(j));
            } catch (Throwable ignored) {
            } finally { loading = false; }
        }, "about-content").start();
    }

    /** 解析：必须是带 sections 数组的对象，否则 null。 */
    static JSONObject parse(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            JSONObject j = new JSONObject(s);
            JSONArray a = j.optJSONArray("sections");
            return a == null || a.length() == 0 ? null : j;
        } catch (Exception e) { return null; }
    }

    /** 当前 App 该显示的分组（items 已过滤），空组去掉。 */
    public static List<JSONObject> sections(JSONObject content, String app) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray secs = content == null ? null : content.optJSONArray("sections");
        if (secs == null) return out;
        for (int i = 0; i < secs.length(); i++) {
            JSONObject s = secs.optJSONObject(i);
            if (s == null || !shows(s, app)) continue;
            JSONArray items = s.optJSONArray("items"), kept = new JSONArray();
            if (items != null) for (int k = 0; k < items.length(); k++) {
                JSONObject it = items.optJSONObject(k);
                if (it != null && !app.equals(it.optString("id")) && shows(it, app) && usable(it)) kept.put(it);
            }
            if (kept.length() == 0) continue;
            try {
                JSONObject copy = new JSONObject(s.toString());
                copy.put("items", kept);
                out.add(copy);
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static boolean shows(JSONObject o, String app) {
        JSONArray only = o.optJSONArray("only"), hide = o.optJSONArray("hide");
        if (only != null && only.length() > 0 && !contains(only, app)) return false;
        return hide == null || !contains(hide, app);
    }

    private static boolean contains(JSONArray a, String v) {
        for (int i = 0; i < a.length(); i++) if (v.equals(a.optString(i))) return true;
        return false;
    }

    /** 能显示的行：抖音卡要有抖音号或码图；App / 链接要有标题和 https 地址。 */
    private static boolean usable(JSONObject it) {
        String kind = it.optString("kind");
        if (it.optString("title", "").isEmpty()) return false;
        if ("douyin".equals(kind)) return !it.optString("qr", "").isEmpty() || !it.optString("douyin_id", "").isEmpty();
        if ("app".equals(kind) || "link".equals(kind)) return it.optString("url", "").startsWith("https://");
        return false;
    }

    /** about/ 下的文件名 → 完整地址；本身就是 https 地址的原样返回。 */
    static String assetUrl(String name) {
        if (name == null || name.isEmpty()) return null;
        if (name.startsWith("https://")) return name;
        if (name.contains("..") || name.contains(":")) return null;
        return BASE + name;
    }

    /** 官网四个图标文件名先用 App 内置的同一张（没网也有图）；其他返回 0，从官网取。 */
    static int bundledIcon(String name) {
        switch (name == null ? "" : name) {
            case "yinduo.png": return ink.pengfei.lvguo.R.drawable.family_yinduo;
            case "douduo.png": return ink.pengfei.lvguo.R.drawable.family_douduo;
            case "guoduo.png": return ink.pengfei.lvguo.R.drawable.family_guoduo;
            case "oneduo.png": return ink.pengfei.lvguo.R.drawable.family_oneduo;
            default: return 0;
        }
    }

    private static String get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(8000);
            h.setReadTimeout(8000);
            h.setRequestProperty("Accept", "application/json");
            if (h.getResponseCode() != 200) return null;
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n, total = 0;
                while ((n = in.read(buf)) > 0 && (total += n) < 131072) bo.write(buf, 0, n);
                return bo.toString("UTF-8");
            }
        } finally { h.disconnect(); }
    }
}
