package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;

import ink.pengfei.lvguo.App;

/**
 * 竖屏剧两侧的「投影」光，和手机版半折叠桌面投影同一套做法：视频像一块立着的屏幕，把画面的光投出去。
 * 手机上折痕在视频下沿、光往下投；电视上换成视频左右两条边、光往两侧投。
 * 1. 镜像：以视频左 / 右边为轴翻过去，贴边那一列就是画面最边上那一列；
 * 2. 按亮度出光：Gamma 1.9 压掉暗部、保留高光，饱和度 ×1.1——画面亮的地方投影才明显；
 * 3. 距离渐糊：贴边就有一层底糊，远端再叠一层更糊的；
 * 4. 距离渐散：贴边和视频同高，远端上下各放出 25%；投影长度 = 视频宽 ×1.25；
 * 5. 明暗：贴边先淡入（前 7%）到 0.38，一半处 0.19，远端淡到全黑；上下边缘 12% 淡出，没有硬边；
 * 6. 底下垫一层环境光：同画面缩到 16px 重度模糊，铺满两侧、越远越淡。
 * 每 ~160ms 用 PixelCopy 取一张 72px 高的小图，后台线程算好左右两张小图，放大绘制，新旧两帧交叉淡化。
 */
public final class AmbientLight extends View {
    public static final String KEY = "ambient_level";
    /** 关 / 亮 / 中 / 暗（档位编号沿用旧存档；亮度倍数见 GAIN） */
    public static final int[] LEVELS = {0, 35, 55, 72};
    public static final String[] LABELS = {"关闭", "亮", "中", "暗"};
    /** 各档整体亮度：「中」= 手机版原值 */
    private static final float[] GAIN = {0f, 1.4f, 1f, 0.7f};
    private static final long INTERVAL_MS = 160, FADE_MS = 200;
    /** 取帧小图高度（平行于视频边的方向；和手机版 72px 同一基准） */
    private static final int CAP = 72;
    private static final float SPREAD = 0.25f, LENGTH = 1.25f, EDGE = 0.12f;
    /** 手机版整层 0.8 不透明 + 滤色叠加；电视底是纯黑，直接按 0.9 画 */
    private static final float OPACITY = 0.9f, GLOW_ALPHA = 0.22f;
    private static final int[] GAMMA = new int[256];
    static { for (int i = 0; i < 256; i++) GAMMA[i] = Math.round(255f * (float) Math.pow(i / 255f, 1.9)); }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler work;
    private SurfaceView source;
    private boolean wanted, running, copying, busy;
    private int failures, blankRun;
    private Frame cur, prev;
    private long fadeStart;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();

    /** 一帧投影：左右各一张（x=0 贴着视频边，往外递增），尺寸单位 = 取帧小图的像素。 */
    private static final class Frame {
        Bitmap left, right;
        int srcH, sideW, outH;
    }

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

    /** 画面宽 < 屏幕宽（左右有黑边）时才投光。 */
    public void setLetterboxed(boolean on) { wanted = on; update(); }

    public void stop() { wanted = false; update(); }

    private void update() {
        boolean on = wanted && level() > 0 && source != null && android.os.Build.VERSION.SDK_INT >= 24;
        if (on == running) return;
        running = on;
        if (on) {
            failures = 0; blankRun = 0;
            if (thread == null) {
                thread = new HandlerThread("ambient-projection");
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
        if (s == null || !s.isValid() || vw <= 0 || vh <= 0 || getWidth() <= 0) return;
        final int w = Math.max(8, Math.round((float) CAP * vw / vh));
        final float side = sideRatio(), gain = GAIN[level()];
        final Bitmap bmp = Bitmap.createBitmap(w, CAP, Bitmap.Config.ARGB_8888);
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
                    Frame f = null;
                    try { if (!blankSkip(bmp)) f = render(bmp, side, gain); } catch (Throwable ignored) { }
                    bmp.recycle();
                    final Frame done = f;
                    ui.post(() -> { busy = false; if (done != null && running) present(done, true); });
                });
            }, ui);
        } catch (Throwable e) { copying = false; bmp.recycle(); }
    }

    /** 两侧空白区宽度 / 视频宽度。 */
    private float sideRatio() {
        if (source == null || source.getWidth() <= 0) return LENGTH;
        float side = Math.max(source.getLeft(), getWidth() - source.getRight());
        return side / source.getWidth();
    }

    /** 换源 / 起播会有几帧全黑：不拿它当光（否则两侧先暗一下再亮）。真黑场连续 5 帧以上照常跟着变暗。 */
    private boolean blankSkip(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(); long sum = 0;
        int[] px = new int[w * h]; b.getPixels(px, 0, w, 0, 0, w, h);
        for (int c : px) sum += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255);
        boolean blank = sum < (long) w * h * 3 * 4;
        blankRun = blank ? blankRun + 1 : 0;
        return blank && blankRun < 5;
    }

    /** 换剧揭幕时直接用新画面把投影铺好（不等下一次取帧、不渐变），和画面同一帧出现。 */
    public void seed(Bitmap small) {
        if (!running || small == null || small.getWidth() <= 0 || small.getHeight() <= 0) return;
        try {
            int w = Math.max(8, Math.round((float) CAP * small.getWidth() / small.getHeight()));
            Bitmap b = Bitmap.createScaledBitmap(small, w, CAP, true);
            Frame f = render(b, sideRatio(), GAIN[level()]);
            if (b != small) b.recycle();
            blankRun = 0;
            present(f, false);
        } catch (Throwable ignored) { }
    }

    private void present(Frame f, boolean fade) {
        boolean firstShow = cur == null;
        if (fade && cur != null) { prev = cur; fadeStart = SystemClock.uptimeMillis(); }
        else { prev = null; fadeStart = 0; }
        cur = f;
        animate().cancel();
        if (!fade) setAlpha(1f);
        else if (getAlpha() < 1f) animate().alpha(1f).setDuration(firstShow ? 420 : 220).start();
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        Frame f = cur;
        if (f == null || source == null) return;
        int vl = source.getLeft(), vr = source.getRight(), vt = source.getTop(), vb = source.getBottom();
        if (vr - vl <= 0 || vb - vt <= 0) return;
        Frame p = prev;
        float mix = fadeStart == 0 ? 1f : Math.min(1f, (SystemClock.uptimeMillis() - fadeStart) / (float) FADE_MS);
        if (p != null && mix < 1f) {
            drawFrame(c, p, 255, vl, vr, vt, vb);
            drawFrame(c, f, Math.round(mix * 255), vl, vr, vt, vb);
            postInvalidateOnAnimation();
        } else {
            prev = null;
            drawFrame(c, f, 255, vl, vr, vt, vb);
        }
    }

    private void drawFrame(Canvas c, Frame f, int alpha, int vl, int vr, int vt, int vb) {
        float unit = (vb - vt) / (float) f.srcH;
        float w = f.sideW * unit, h = f.outH * unit, top = (vt + vb) / 2f - h / 2f;
        paint.setAlpha(alpha);
        dst.set(vr, top, vr + w, top + h);
        c.drawBitmap(f.right, null, dst, paint);
        c.save();
        c.scale(-1f, 1f, vl, 0f);   // 左侧：以视频左边为轴镜像，x=0 贴着左边往外
        dst.set(vl, top, vl + w, top + h);
        c.drawBitmap(f.left, null, dst, paint);
        c.restore();
    }

    // ---------------------------------------------------------------- 投影计算（后台线程，全是小图）

    private static Frame render(Bitmap src, float sideRatio, float gain) {
        final int W = src.getWidth(), H = src.getHeight(), n = W * H;
        int[] px = new int[n];
        src.getPixels(px, 0, W, 0, 0, W, H);
        int[] r = new int[n], g = new int[n], b = new int[n];
        for (int i = 0; i < n; i++) {
            int c = px[i];
            int rr = GAMMA[(c >> 16) & 255], gg = GAMMA[(c >> 8) & 255], bb = GAMMA[c & 255];
            int gray = (rr * 77 + gg * 150 + bb * 29) >> 8;
            r[i] = clamp(gray + (rr - gray) * 11 / 10);
            g[i] = clamp(gray + (gg - gray) * 11 / 10);
            b[i] = clamp(gray + (bb - gray) * 11 / 10);
        }
        // 环境光：缩到 16px（平行视频边的方向）再重度模糊
        final int GH = 16, GW = Math.max(4, Math.round(16f * W / H));
        int[][] glow = downsample(r, g, b, W, H, GW, GH);
        blur(glow, GW, GH, 2, 3);
        // 投影：贴边就有一层底糊，远端再糊一层，按距离在两者之间过渡
        int[][] near = {r.clone(), g.clone(), b.clone()};
        blur(near, W, H, 2, 3);
        int[][] far = {near[0].clone(), near[1].clone(), near[2].clone()};
        blur(far, W, H, 3, 2);

        final int len = Math.max(2, Math.round(W * LENGTH));
        final int sideW = Math.max(len, Math.min(W * 3, (int) Math.ceil(W * sideRatio)));
        final int outH = Math.round(H * (1 + 2 * SPREAD));
        final float cy = outH / 2f, hy = H / 2f, edge = Math.max(1f, H * EDGE);
        int[] outL = new int[sideW * outH], outR = new int[sideW * outH];
        for (int x = 0; x < sideW; x++) {
            float t = x / (float) (len - 1), tm = Math.min(t, 1f);
            float fall = t <= 1f ? falloff(t) * OPACITY * gain : 0f;
            float k = 1f + 2f * SPREAD * tm;
            int d = Math.min(W - 1, (int) (x / LENGTH));
            int colL = d, colR = W - 1 - d;
            float tg = x / (float) Math.max(1, sideW - 1);
            float gf = glowMask(tg) * GLOW_ALPHA * OPACITY * gain;
            float gxL = tg * (GW - 1), gxR = (GW - 1) - gxL;
            for (int y = 0; y < outH; y++) {
                float lr = 0, lg = 0, lb = 0, rr = 0, rg = 0, rb = 0;
                if (fall > 0f) {
                    float sy = (y - cy) / k + hy;
                    if (sy >= 0f && sy <= H - 1) {
                        float ef = Math.min(1f, Math.min(sy, H - 1 - sy) / edge);
                        if (ef > 0f) {
                            float m = fall * ef, a = 1f - tm;
                            int row = (int) sy * W, iL = row + colL, iR = row + colR;
                            lr = (near[0][iL] * a + far[0][iL] * tm) * m;
                            lg = (near[1][iL] * a + far[1][iL] * tm) * m;
                            lb = (near[2][iL] * a + far[2][iL] * tm) * m;
                            rr = (near[0][iR] * a + far[0][iR] * tm) * m;
                            rg = (near[1][iR] * a + far[1][iR] * tm) * m;
                            rb = (near[2][iR] * a + far[2][iR] * tm) * m;
                        }
                    }
                }
                if (gf > 0f) {
                    float gy = y / (float) Math.max(1, outH - 1) * (GH - 1);
                    lr += sample(glow[0], GW, GH, gxL, gy) * gf; lg += sample(glow[1], GW, GH, gxL, gy) * gf; lb += sample(glow[2], GW, GH, gxL, gy) * gf;
                    rr += sample(glow[0], GW, GH, gxR, gy) * gf; rg += sample(glow[1], GW, GH, gxR, gy) * gf; rb += sample(glow[2], GW, GH, gxR, gy) * gf;
                }
                int o = y * sideW + x;
                outL[o] = 0xFF000000 | (clamp((int) lr) << 16) | (clamp((int) lg) << 8) | clamp((int) lb);
                outR[o] = 0xFF000000 | (clamp((int) rr) << 16) | (clamp((int) rg) << 8) | clamp((int) rb);
            }
        }
        Frame f = new Frame();
        f.left = Bitmap.createBitmap(outL, sideW, outH, Bitmap.Config.ARGB_8888);
        f.right = Bitmap.createBitmap(outR, sideW, outH, Bitmap.Config.ARGB_8888);
        f.srcH = H; f.sideW = sideW; f.outH = outH;
        return f;
    }

    /** 投影明暗：贴边 0 → 7% 处 0.38 → 一半处 0.19 → 远端 0。 */
    private static float falloff(float t) {
        if (t < 0.07f) return 0.38f * t / 0.07f;
        if (t < 0.5f) return 0.38f + (0.19f - 0.38f) * (t - 0.07f) / 0.43f;
        return Math.max(0f, 0.19f * (1f - t) / 0.5f);
    }

    /** 环境光明暗：贴边 0.9 → 45% 处 0.45 → 最远 0。 */
    private static float glowMask(float t) {
        if (t < 0.45f) return 0.9f + (0.45f - 0.9f) * t / 0.45f;
        return Math.max(0f, 0.45f * (1f - t) / 0.55f);
    }

    private static int clamp(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    private static float sample(int[] ch, int w, int h, float x, float y) {
        int x0 = Math.max(0, Math.min(w - 1, (int) x)), y0 = Math.max(0, Math.min(h - 1, (int) y));
        int x1 = Math.min(w - 1, x0 + 1), y1 = Math.min(h - 1, y0 + 1);
        float fx = x - x0, fy = y - y0;
        float top = ch[y0 * w + x0] * (1 - fx) + ch[y0 * w + x1] * fx;
        float bot = ch[y1 * w + x0] * (1 - fx) + ch[y1 * w + x1] * fx;
        return top * (1 - fy) + bot * fy;
    }

    private static int[][] downsample(int[] r, int[] g, int[] b, int w, int h, int ow, int oh) {
        int[][] out = new int[3][ow * oh];
        for (int oy = 0; oy < oh; oy++) {
            int y0 = oy * h / oh, y1 = Math.max(y0 + 1, (oy + 1) * h / oh);
            for (int ox = 0; ox < ow; ox++) {
                int x0 = ox * w / ow, x1 = Math.max(x0 + 1, (ox + 1) * w / ow);
                long sr = 0, sg = 0, sb = 0; int cnt = 0;
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
                    int i = y * w + x; sr += r[i]; sg += g[i]; sb += b[i]; cnt++;
                }
                int o = oy * ow + ox;
                out[0][o] = (int) (sr / cnt); out[1][o] = (int) (sg / cnt); out[2][o] = (int) (sb / cnt);
            }
        }
        return out;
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
