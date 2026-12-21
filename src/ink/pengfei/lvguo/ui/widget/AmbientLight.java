package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.SurfaceView;
import android.view.View;

import ink.pengfei.lvguo.App;

/**
 * 竖屏剧两侧的环境光：封面模糊铺底，静止不动。
 * 每部剧只处理一次封面小图（48px 宽、模糊、压暗），放大铺满整屏垫在视频下面；
 * 播放中不取帧、不换图，换剧时才换一张。只在画面没铺满屏幕（左右有黑边）时显示。
 */
public final class AmbientLight extends View {
    public static final String KEY = "ambient_level";
    /** 关 / 亮 / 中 / 暗（档位编号沿用旧存档） */
    public static final int[] LEVELS = {0, 35, 55, 72};
    public static final String[] LABELS = {"关闭", "亮", "中", "暗"};
    /** 各档铺底亮度（宁暗勿亮） */
    private static final float[] GAIN = {0f, 0.5f, 0.38f, 0.26f};
    private static final int SMALL_W = 48;

    private static final java.util.Map<String, Bitmap> CACHE = new java.util.LinkedHashMap<String, Bitmap>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> e) { return size() > 40; }
    };

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect srcRect = new Rect();
    private final RectF dst = new RectF();
    private SurfaceView source;
    private boolean wanted, running;
    private String coverUrl = "", shownKey = "";
    private Bitmap art;

    public AmbientLight(Context c) {
        super(c);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
        setVisibility(GONE);
    }

    public static int level() {
        int i = App.prefs().getInt(KEY, 2);
        return Math.max(0, Math.min(LEVELS.length - 1, i));
    }

    /** 设置改了：刷新开关和亮度。 */
    public void applyLevel() { shownKey = ""; update(); }

    public void attach(SurfaceView surface) { source = surface; }

    /** 当前剧的封面；同一张不重复处理。 */
    public void setCover(String url) {
        String u = url == null ? "" : url;
        if (u.equals(coverUrl)) return;
        coverUrl = u;
        shownKey = "";
        if (running) load();
    }

    /** 画面宽 < 屏幕宽（左右有黑边）时才铺背景。 */
    public void setLetterboxed(boolean on) { wanted = on; update(); }

    public void stop() { wanted = false; update(); }

    /** 旧接口：换剧揭幕时传入的画面小图。静态铺底不用画面，忽略。 */
    public void seed(Bitmap small) { }

    private void update() {
        boolean on = wanted && level() > 0 && !coverUrl.isEmpty();
        if (on == running) { if (on) load(); return; }
        running = on;
        animate().cancel();
        if (on) {
            if (art == null) setAlpha(0f);
            setVisibility(VISIBLE);
            load();
        } else {
            animate().alpha(0f).setDuration(220).withEndAction(() -> {
                if (!running) { setVisibility(GONE); setAlpha(1f); }
            }).start();
        }
    }

    private void load() {
        final int lv = level();
        final String url = coverUrl, key = url + "#" + lv;
        if (key.equals(shownKey)) return;
        Bitmap hit;
        synchronized (CACHE) { hit = CACHE.get(key); }
        if (hit != null) { show(hit, key); return; }
        ink.pengfei.lvguo.img.ImageLoader.bitmap(url, 240, b -> {
            if (!url.equals(coverUrl) || lv != level() || b == null) return;
            Bitmap out;
            try { out = make(b, GAIN[lv]); } catch (Throwable e) { return; }
            synchronized (CACHE) { CACHE.put(key, out); }
            show(out, key);
        });
    }

    private void show(Bitmap b, String key) {
        boolean first = art == null;
        art = b; shownKey = key;
        if (running && (first || getAlpha() < 1f)) { animate().cancel(); animate().alpha(1f).setDuration(300).start(); }
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        Bitmap b = art;
        if (b == null) return;
        int vw = getWidth(), vh = getHeight(), bw = b.getWidth(), bh = b.getHeight();
        if (vw <= 0 || vh <= 0 || bw <= 0 || bh <= 0) return;
        // 等比铺满（居中裁切）
        float want = (float) vw / vh, have = (float) bw / bh;
        if (have > want) { int w = Math.max(1, Math.round(bh * want)); srcRect.set((bw - w) / 2, 0, (bw - w) / 2 + w, bh); }
        else { int h = Math.max(1, Math.round(bw / want)); srcRect.set(0, (bh - h) / 2, bw, (bh - h) / 2 + h); }
        dst.set(0, 0, vw, vh);
        c.drawBitmap(b, srcRect, dst, paint);
    }

    /** 封面缩成 48px 宽，重糊、压暗，出一张小图（放大铺满本来就是糊的，看不出颗粒）。 */
    static Bitmap make(Bitmap src, float gain) {
        int W = SMALL_W, H = Math.max(8, Math.round((float) SMALL_W * src.getHeight() / Math.max(1, src.getWidth())));
        Bitmap small = Bitmap.createScaledBitmap(src, W, H, true);
        int n = W * H;
        int[] px = new int[n];
        small.getPixels(px, 0, W, 0, 0, W, H);
        if (small != src) small.recycle();
        int[][] ch = new int[3][n];
        for (int i = 0; i < n; i++) { int c = px[i]; ch[0][i] = (c >> 16) & 255; ch[1][i] = (c >> 8) & 255; ch[2][i] = c & 255; }
        blur(ch, W, H, 3, 3);
        for (int i = 0; i < n; i++)
            px[i] = 0xFF000000 | (clamp(ch[0][i] * gain) << 16) | (clamp(ch[1][i] * gain) << 8) | clamp(ch[2][i] * gain);
        return Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888);
    }

    private static int clamp(float v) { return v <= 0 ? 0 : (v >= 255 ? 255 : (int) v); }

    /** 可分离均值模糊，多遍近似高斯；边缘按最近像素延伸。 */
    private static void blur(int[][] img, int w, int h, int radius, int passes) {
        int[] tmp = new int[w * h];
        int span = 2 * radius + 1;
        for (int[] ch : img) {
            for (int p = 0; p < passes; p++) {
                for (int y = 0; y < h; y++) {
                    int row = y * w, sum = 0;
                    for (int i = -radius; i <= radius; i++) sum += ch[row + Math.min(w - 1, Math.max(0, i))];
                    for (int x = 0; x < w; x++) {
                        tmp[row + x] = sum / span;
                        sum += ch[row + Math.min(w - 1, x + radius + 1)] - ch[row + Math.max(0, x - radius)];
                    }
                }
                for (int x = 0; x < w; x++) {
                    int sum = 0;
                    for (int i = -radius; i <= radius; i++) sum += tmp[Math.min(h - 1, Math.max(0, i)) * w + x];
                    for (int y = 0; y < h; y++) {
                        ch[y * w + x] = sum / span;
                        sum += tmp[Math.min(h - 1, y + radius + 1) * w + x] - tmp[Math.max(0, y - radius) * w + x];
                    }
                }
            }
        }
    }

}
