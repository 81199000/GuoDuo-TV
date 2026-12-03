package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;

import ink.pengfei.lvguo.App;

/**
 * 竖屏剧两侧的实时延展背景：把画面左 / 右最外侧一条（宽 STRIP）镜像拉伸铺满对应一侧，
 * 贴边处只轻糊、和画面边缘同一高度同一颜色，越往外越糊越暗，整屏像一块横屏。
 * 每 ~66ms 取一张小图（约 15 帧/秒），后台线程算好左右两张小图直接替换，加一点帧间平滑防抖；画面基本没变就不重画，省 GPU。
 * 只在画面没铺满屏幕（左右有黑边）时工作；横屏铺满时淡出并停止取帧。
 * 另有一层 {@link #edgeCover()} 叠在视频层上面，往画面里多盖 EDGE_DP：
 * 视频层最外几列常带解码补边 / 缩放锐化过冲，贴着环境光会显成一闪一闪的亮线。
 */
public final class AmbientLight extends View {
    public static final String KEY = "ambient_level";
    /** 关 / 亮 / 中 / 暗（档位编号沿用旧存档；最外侧亮度见 GAIN，贴边一律和画面同亮度，接缝看不出来） */
    public static final int[] LEVELS = {0, 35, 55, 72};
    public static final String[] LABELS = {"关闭", "亮", "中", "暗"};
    private static final float[] GAIN = {0f, 0.6f, 0.42f, 0.26f};
    private static final long INTERVAL_MS = 66;
    /** 取帧小图宽；每侧输出 SIDE 列；取画面外侧 STRIP 宽度拉伸；帧间平滑权重 */
    private static final int CAP_W = 36, SIDE = 32;
    private static final float STRIP = 0.3f, SMOOTH = 0.45f, STILL = 1.5f, CUT = 24f;
    /** 往画面内侧多盖的宽度（dp），用贴边那一列的颜色铺 */
    private static final float EDGE_DP = 3f;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler work;
    private SurfaceView source;
    private boolean wanted, running, copying, busy;
    private int failures, blankRun;
    private Bitmap cap;
    private Frame cur;

    /** 两侧各一张小图 + 平滑用的累计值。 */
    static final class Frame { Bitmap left, right, edgeL, edgeR; float[] acc; }
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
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
                thread = new HandlerThread("ambient-extend");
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
            animate().alpha(0f).setDuration(220).withEndAction(() -> {
                if (!running) { setVisibility(GONE); cur = null; setAlpha(1f); }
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
        if (s == null || !s.isValid() || vw <= 0 || vh <= 0) return;
        int h = Math.max(8, Math.round((float) CAP_W * vh / vw));
        if (cap == null || cap.getHeight() != h) cap = Bitmap.createBitmap(CAP_W, h, Bitmap.Config.ARGB_8888);
        final Bitmap bmp = cap;
        final float gain = GAIN[level()];
        final float[] prev = cur == null ? null : cur.acc;
        copying = true;
        try {
            PixelCopy.request(source, bmp, result -> {
                copying = false;
                if (!running || result != PixelCopy.SUCCESS) {
                    if (running && ++failures > 20) { running = false; setVisibility(GONE); }
                    return;
                }
                failures = 0;
                busy = true;
                work.post(() -> {
                    Frame f = null;
                    try { if (!blankSkip(bmp)) f = render(bmp, gain, prev); } catch (Throwable ignored) { }
                    final Frame done = f;
                    ui.post(() -> { busy = false; if (done != null && running) present(done); });
                });
            }, ui);
        } catch (Throwable e) { copying = false; }
    }

    /** 换源 / 起播会有几帧全黑：不拿它当背景（否则两侧先暗一下再亮）。真黑场连续 4 帧以上照常跟着变暗。 */
    private boolean blankSkip(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(); long sum = 0;
        int[] px = new int[w * h]; b.getPixels(px, 0, w, 0, 0, w, h);
        for (int c : px) sum += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255);
        boolean blank = sum < (long) w * h * 3 * 4;
        blankRun = blank ? blankRun + 1 : 0;
        return blank && blankRun < 4;
    }

    /** 换剧揭幕时直接用新画面把两侧铺好（不平滑、不等下一次取帧），和画面同一帧出现。 */
    public void seed(Bitmap small) {
        if (!running || small == null || small.getWidth() <= 0 || small.getHeight() <= 0) return;
        try {
            blankRun = 0;
            present(render(small, GAIN[level()], null));
        } catch (Throwable ignored) { }
    }

    private void present(Frame f) {
        boolean first = cur == null;
        cur = f;
        if (first) { animate().cancel(); animate().alpha(1f).setDuration(300).start(); }
        invalidate();
        if (cover != null) cover.invalidate();
    }

    private View cover;

    /** 盖住画面左右最外几列的细条，必须加在视频层之后（视频层会把画在它前面的内容挖空）。显隐、透明度跟随本层。 */
    public View edgeCover() {
        if (cover == null) {
            cover = new View(getContext()) {
                @Override protected void onDraw(Canvas c) { drawEdges(c); }
            };
            cover.setFocusable(false);
            cover.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            cover.setWillNotDraw(false);
        }
        return cover;
    }

    @Override public void setVisibility(int v) { super.setVisibility(v); if (cover != null) cover.invalidate(); }

    @Override public void invalidate() { super.invalidate(); if (cover != null) cover.invalidate(); }

    /** 贴边那一列横向拉宽，盖在画面最外 EDGE_DP 上；颜色就是环境光贴边的颜色，看不出接缝。 */
    public void drawEdges(Canvas c) {
        Frame f = cur;
        if (f == null || source == null || getVisibility() != VISIBLE) return;
        float a = getAlpha();
        if (a <= 0f) return;
        // 换剧遮罩（夹在本层和视频层之间）露着时不画，否则黑幕上会留两条细边
        if (getParent() instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) getParent();
            int from = g.indexOfChild(this), to = g.indexOfChild(source);
            for (int i = from + 1; i < to; i++) {
                View v = g.getChildAt(i);
                if (v.getVisibility() == VISIBLE && v.getAlpha() > 0f) { cover.postInvalidateDelayed(100); return; }
            }
        }
        // 本层淡入淡出走 animate()，不会回调 setAlpha：动画期间每帧重画跟上透明度
        if (a < 1f) cover.postInvalidateOnAnimation();
        paint.setAlpha(Math.round(a * 255));
        float vl = source.getLeft(), vr = source.getRight(), vt = source.getTop(), vb = source.getBottom();
        if (vr - vl <= 0 || vb - vt <= 0) return;
        float e = Math.min((vr - vl) / 8f, Math.max(4f, Math.round(EDGE_DP * getResources().getDisplayMetrics().density)));
        dst.set(vr - e, vt, vr, vb);
        c.drawBitmap(f.edgeR, null, dst, paint);
        dst.set(vl, vt, vl + e, vb);
        c.drawBitmap(f.edgeL, null, dst, paint);
        paint.setAlpha(255);
    }

    @Override protected void onDraw(Canvas c) {
        Frame f = cur;
        if (f == null || source == null) return;
        float vl = source.getLeft(), vr = source.getRight(), vt = source.getTop(), vb = source.getBottom();
        if (vr - vl <= 0 || vb - vt <= 0) return;
        dst.set(vr, vt, getWidth(), vb);
        c.drawBitmap(f.right, null, dst, paint);
        c.save();
        c.scale(-1f, 1f, vl, 0f);   // 左侧：以画面左边为轴镜像，x=0 贴着左边往外
        dst.set(vl, vt, vl + vl, vb);
        c.drawBitmap(f.left, null, dst, paint);
        c.restore();
    }

    // ---------------------------------------------------------------- 计算（后台线程，全是小图）

    /**
     * 两侧各一张 SIDE×H 小图（x=0 贴着画面边，往外递增）：
     * 第 x 列取画面外侧 STRIP 宽度内的镜像位置，贴边用轻糊版、越往外越接近重糊版，亮度从 1 降到 edge（最外侧）。
     * prev（上一帧的累计值）尺寸对得上时按 SMOOTH 平滑，防止画面细碎变化让两侧抖；揭幕 / 尺寸变了直接用新帧。
     */
    static Frame render(Bitmap src, float edge, float[] prev) {
        final int W = src.getWidth(), H = src.getHeight(), n = W * H;
        int[] px = new int[n];
        src.getPixels(px, 0, W, 0, 0, W, H);
        int[][] near = new int[3][n];
        for (int i = 0; i < n; i++) { int c = px[i]; near[0][i] = (c >> 16) & 255; near[1][i] = (c >> 8) & 255; near[2][i] = c & 255; }
        blur(near, W, H, 1, 2);
        int[][] far = {near[0].clone(), near[1].clone(), near[2].clone()};
        blur(far, W, H, 3, 3);
        final float span = Math.max(1f, STRIP * W - 1);
        float[] out = new float[2 * 3 * SIDE * H];
        for (int x = 0; x < SIDE; x++) {
            float u = x / (float) (SIDE - 1), m = (float) Math.sqrt(u), g = 1f - (1f - edge) * (float) Math.sqrt(u);
            float sl = u * span, sr = (W - 1) - sl;
            for (int y = 0; y < H; y++) for (int k = 0; k < 3; k++) {
                int o = ((y * SIDE + x) * 3 + k) * 2;
                out[o] = (lerpX(near[k], W, y, sl) * (1 - m) + lerpX(far[k], W, y, sl) * m) * g;
                out[o + 1] = (lerpX(near[k], W, y, sr) * (1 - m) + lerpX(far[k], W, y, sr) * m) * g;
            }
        }
        if (prev != null && prev.length == out.length) {
            float diff = 0;
            for (int i = 0; i < out.length; i++) diff += Math.abs(out[i] - prev[i]);
            diff /= out.length;
            if (diff < CUT) {   // 切镜头（整体大变）直接用新帧跟上；小变化才平滑防抖
                float moved = 0;
                for (int i = 0; i < out.length; i++) { out[i] = prev[i] * SMOOTH + out[i] * (1 - SMOOTH); moved = Math.max(moved, Math.abs(out[i] - prev[i])); }
                if (moved < STILL) return null;   // 静止画面：沿用上一帧，不上传纹理不重画
            }
        }
        int[] l = new int[SIDE * H], r = new int[SIDE * H];
        for (int i = 0; i < SIDE * H; i++) {
            int o = i * 6;
            l[i] = 0xFF000000 | (clamp(out[o]) << 16) | (clamp(out[o + 2]) << 8) | clamp(out[o + 4]);
            r[i] = 0xFF000000 | (clamp(out[o + 1]) << 16) | (clamp(out[o + 3]) << 8) | clamp(out[o + 5]);
        }
        Frame f = new Frame();
        f.left = Bitmap.createBitmap(l, SIDE, H, Bitmap.Config.ARGB_8888);
        f.right = Bitmap.createBitmap(r, SIDE, H, Bitmap.Config.ARGB_8888);
        // 贴边一列单独成图：直接拿整图拉伸会被双线性采样串进外侧一列，接缝处发暗
        f.edgeL = Bitmap.createBitmap(f.left, 0, 0, 1, H);
        f.edgeR = Bitmap.createBitmap(f.right, 0, 0, 1, H);
        f.acc = out;
        return f;
    }

    private static float lerpX(int[] ch, int w, int y, float x) {
        int x0 = (int) x, x1 = Math.min(w - 1, x0 + 1);
        float f = x - x0;
        return ch[y * w + x0] * (1 - f) + ch[y * w + x1] * f;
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

    @Override protected void onDetachedFromWindow() {
        running = false;
        ui.removeCallbacks(tick);
        if (thread != null) { thread.quitSafely(); thread = null; work = null; }
        super.onDetachedFromWindow();
    }
}
