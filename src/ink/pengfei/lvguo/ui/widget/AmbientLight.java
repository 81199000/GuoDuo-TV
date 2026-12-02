package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;

import ink.pengfei.lvguo.App;

/**
 * 竖屏剧的「模糊铺满」背景：把同一画面等比放大到屏宽、裁中间一条，重度模糊再压暗，铺满整块横屏；
 * 竖屏画面浮在上面，左右各一条柔和暗边。整屏看起来是一块横屏，而不是中间一条小竖屏。
 * 不眼花：每 ~600ms 才取一帧，新旧两帧用 ~0.9s 缓入缓出地交叉淡化；背景比画面暗一截，视线留在中间。
 * 只在画面没铺满屏幕（左右有黑边）时工作；横屏铺满时淡出并停止取帧。
 */
public final class AmbientLight extends View {
    public static final String KEY = "ambient_level";
    /** 关 / 亮 / 中 / 暗（档位编号沿用旧存档；背景亮度见 GAIN） */
    public static final int[] LEVELS = {0, 35, 55, 72};
    public static final String[] LABELS = {"关闭", "亮", "中", "暗"};
    /** 各档背景亮度（相对原画面） */
    private static final float[] GAIN = {0f, 0.72f, 0.56f, 0.40f};
    private static final long INTERVAL_MS = 600, FADE_MS = 900;
    /** 取帧小图宽度；裁成屏幕比例后约 48×27，模糊后放大到 96×54 再模糊一遍，铺满时没有色块 */
    private static final int CAP_W = 48, OUT_W = 96;
    /** 画面左右暗边宽度（dp）和最深处不透明度 */
    private static final float SHADOW_DP = 56f, SHADOW_ALPHA = 0.55f;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler work;
    private SurfaceView source;
    private boolean wanted, running, copying, busy;
    private int failures, blankRun;
    private Bitmap cur, prev;
    private long fadeStart;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint shadeL = new Paint(), shadeR = new Paint();
    private float shadeKeyL = Float.NaN, shadeKeyR = Float.NaN;
    private final RectF dst = new RectF();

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

    /** 设置改了：刷新开关（亮度从下一帧起生效）。 */
    public void applyLevel() { update(); }

    public void attach(SurfaceView surface) { source = surface; }

    /** 画面宽 < 屏幕宽（左右有黑边）时才铺背景。 */
    public void setLetterboxed(boolean on) { wanted = on; update(); }

    public void stop() { wanted = false; update(); }

    private void update() {
        boolean on = wanted && level() > 0 && source != null && android.os.Build.VERSION.SDK_INT >= 24;
        if (on == running) return;
        running = on;
        if (on) {
            failures = 0; blankRun = 0;
            if (thread == null) {
                thread = new HandlerThread("ambient-fill");
                thread.start();
                work = new Handler(thread.getLooper());
            }
            animate().cancel();
            if (cur == null) setAlpha(0f);
            setVisibility(VISIBLE);
            ui.removeCallbacks(tick); ui.post(tick);
        } else {
            ui.removeCallbacks(tick);
            animate().cancel();
            animate().alpha(0f).setDuration(260).withEndAction(() -> {
                if (!running) { setVisibility(GONE); cur = null; prev = null; setAlpha(1f); }
            }).start();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            grab();
            ui.postDelayed(this, INTERVAL_MS);
        }
    };

    private void grab() {
        if (copying || busy || work == null || source == null || android.os.Build.VERSION.SDK_INT < 24) return;
        android.view.Surface s = source.getHolder().getSurface();
        int vw = source.getWidth(), vh = source.getHeight();
        if (s == null || !s.isValid() || vw <= 0 || vh <= 0 || getWidth() <= 0 || getHeight() <= 0) return;
        final int h = Math.max(8, Math.round((float) CAP_W * vh / vw));
        final float screen = getWidth() / (float) getHeight(), gain = GAIN[level()];
        final Bitmap bmp = Bitmap.createBitmap(CAP_W, h, Bitmap.Config.ARGB_8888);
        final Handler worker = work;
        copying = true;
        try {
            PixelCopy.request(source, bmp, result -> {
                copying = false;
                if (!running || result != PixelCopy.SUCCESS) {
                    bmp.recycle();
                    if (running && ++failures > 20) { running = false; setVisibility(GONE); }
                    return;
                }
                failures = 0;
                busy = true;
                worker.post(() -> {
                    Bitmap f = null;
                    try { if (!blankSkip(bmp)) f = render(bmp, screen, gain); } catch (Throwable ignored) { }
                    bmp.recycle();
                    final Bitmap done = f;
                    ui.post(() -> { busy = false; if (done != null && running) present(done, true); });
                });
            }, ui);
        } catch (Throwable e) { copying = false; bmp.recycle(); }
    }

    /** 换源 / 起播会有几帧全黑：不拿它当背景（否则先暗一下再亮）。真黑场连续 3 次以上照常跟着变暗。 */
    private boolean blankSkip(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(); long sum = 0;
        int[] px = new int[w * h]; b.getPixels(px, 0, w, 0, 0, w, h);
        for (int c : px) sum += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255);
        boolean blank = sum < (long) w * h * 3 * 4;
        blankRun = blank ? blankRun + 1 : 0;
        return blank && blankRun < 3;
    }

    /** 换剧揭幕时直接用新画面把背景铺好（不等下一次取帧、不渐变），和画面同一帧出现。 */
    public void seed(Bitmap small) {
        if (!running || small == null || small.getWidth() <= 0 || small.getHeight() <= 0 || getHeight() <= 0) return;
        try {
            Bitmap f = render(small, getWidth() / (float) getHeight(), GAIN[level()]);
            blankRun = 0;
            present(f, false);
        } catch (Throwable ignored) { }
    }

    private void present(Bitmap f, boolean fade) {
        boolean firstShow = cur == null;
        if (fade && cur != null) { prev = cur; fadeStart = SystemClock.uptimeMillis(); }
        else { prev = null; fadeStart = 0; }
        cur = f;
        animate().cancel();
        if (!fade) setAlpha(1f);
        else if (getAlpha() < 1f) animate().alpha(1f).setDuration(firstShow ? 500 : 260).start();
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        Bitmap f = cur;
        if (f == null) return;
        dst.set(0, 0, getWidth(), getHeight());
        Bitmap p = prev;
        float mix = fadeStart == 0 ? 1f : Math.min(1f, (SystemClock.uptimeMillis() - fadeStart) / (float) FADE_MS);
        if (p != null && mix < 1f) {
            paint.setAlpha(255);
            c.drawBitmap(p, null, dst, paint);
            paint.setAlpha(Math.round(ease(mix) * 255));
            c.drawBitmap(f, null, dst, paint);
            postInvalidateOnAnimation();
        } else {
            prev = null;
            paint.setAlpha(255);
            c.drawBitmap(f, null, dst, paint);
        }
        drawShadow(c);
    }

    /** 画面左右各一条由深到浅的暗边：竖屏画面像浮在背景上，边界不生硬。 */
    private void drawShadow(Canvas c) {
        if (source == null || source.getWidth() <= 0) return;
        float l = source.getLeft(), r = source.getRight(), h = getHeight();
        float sw = SHADOW_DP * getResources().getDisplayMetrics().density;
        int dark = Math.round(SHADOW_ALPHA * 255) << 24;
        if (l != shadeKeyL) { shadeKeyL = l; shadeL.setShader(new LinearGradient(l, 0, l - sw, 0, dark, 0, Shader.TileMode.CLAMP)); }
        if (r != shadeKeyR) { shadeKeyR = r; shadeR.setShader(new LinearGradient(r, 0, r + sw, 0, dark, 0, Shader.TileMode.CLAMP)); }
        c.drawRect(Math.max(0, l - sw), 0, l, h, shadeL);
        c.drawRect(r, 0, Math.min(getWidth(), r + sw), h, shadeR);
    }

    private static float ease(float t) { return t * t * (3f - 2f * t); }

    // ---------------------------------------------------------------- 背景计算（后台线程，全是小图）

    /** 等比放大到屏宽、裁中间一条屏幕比例的带子 → 模糊 → 放大一倍再模糊（铺满时没有色块）→ 压暗。 */
    static Bitmap render(Bitmap src, float screenAspect, float gain) {
        final int W = src.getWidth(), H = src.getHeight();
        int[] px = new int[W * H];
        src.getPixels(px, 0, W, 0, 0, W, H);
        // 竖屏画面放大到屏宽后，屏幕里看到的是中间这一条：宽 W、高 W/屏幕比例
        int ch = Math.max(4, Math.min(H, Math.round(W / Math.max(0.1f, screenAspect))));
        int y0 = (H - ch) / 2;
        int[][] img = new int[3][W * ch];
        for (int y = 0; y < ch; y++) for (int x = 0; x < W; x++) {
            int c = px[(y0 + y) * W + x], o = y * W + x;
            img[0][o] = (c >> 16) & 255; img[1][o] = (c >> 8) & 255; img[2][o] = c & 255;
        }
        blur(img, W, ch, 3, 3);
        final int OW = OUT_W, OH = Math.max(4, Math.round(OUT_W * ch / (float) W));
        int[][] up = new int[3][OW * OH];
        for (int y = 0; y < OH; y++) {
            float sy = (y + 0.5f) * ch / OH - 0.5f;
            for (int x = 0; x < OW; x++) {
                float sx = (x + 0.5f) * W / OW - 0.5f;
                for (int k = 0; k < 3; k++) up[k][y * OW + x] = Math.round(sample(img[k], W, ch, sx, sy));
            }
        }
        blur(up, OW, OH, 2, 2);
        int[] out = new int[OW * OH];
        for (int i = 0; i < out.length; i++) {
            int r = clamp(Math.round(up[0][i] * gain)), g = clamp(Math.round(up[1][i] * gain)), b = clamp(Math.round(up[2][i] * gain));
            out[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return Bitmap.createBitmap(out, OW, OH, Bitmap.Config.ARGB_8888);
    }

    private static int clamp(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    private static float sample(int[] ch, int w, int h, float x, float y) {
        x = Math.max(0f, Math.min(w - 1f, x)); y = Math.max(0f, Math.min(h - 1f, y));
        int x0 = (int) x, y0 = (int) y, x1 = Math.min(w - 1, x0 + 1), y1 = Math.min(h - 1, y0 + 1);
        float fx = x - x0, fy = y - y0;
        float top = ch[y0 * w + x0] * (1 - fx) + ch[y0 * w + x1] * fx;
        float bot = ch[y1 * w + x0] * (1 - fx) + ch[y1 * w + x1] * fx;
        return top * (1 - fy) + bot * fy;
    }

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

    @Override protected void onDetachedFromWindow() {
        running = false;
        ui.removeCallbacks(tick);
        if (thread != null) { thread.quitSafely(); thread = null; work = null; }
        super.onDetachedFromWindow();
    }
}
