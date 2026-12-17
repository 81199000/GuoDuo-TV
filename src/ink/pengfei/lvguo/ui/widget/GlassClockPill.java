package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 播放器右上角时间胶囊（照抖多灵动岛外圈的做法）：
 * 半透明「液态玻璃」底 + 顶部高光，外圈一条彩虹线按播放进度从顶端正中顺时针走一圈，
 * 彩虹本身慢慢转（8 秒一圈），进度头颜色一直在变。电视上视频是 SurfaceView，
 * 拿不到背后像素做真模糊，所以玻璃用深色半透明 + 渐变高光 + 发丝描边来模拟。
 */
public class GlassClockPill extends FrameLayout {
    private final TextView text;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hair = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path capsule = new Path(), seg = new Path();
    private final PathMeasure measure = new PathMeasure();
    private final RectF box = new RectF();
    private final Matrix spin = new Matrix();
    /** 「设置 → 外观 → 时间外圈」：彩虹进度 / 白色进度 / 无 */
    public static final String KEY_RING = "clock_ring";
    public static final String[] RING_LABELS = {"彩虹进度", "白色进度", "无"};
    public static int ringStyle() { return Math.max(0, Math.min(2, ink.pengfei.lvguo.App.prefs().getInt(KEY_RING, 0))); }
    private int style = 0;
    public void setRingStyle(int s) { if (s == style) return; style = s; invalidate(); }
    private SweepGradient rainbow;
    private float progress = 0f, stroke;
    private final long born = SystemClock.uptimeMillis();

    private static final int[] RAINBOW;
    static {
        float[] hues = {0f, .08f, .15f, .33f, .5f, .6f, .75f, .88f, 1f};
        RAINBOW = new int[hues.length];
        for (int i = 0; i < hues.length; i++)
            RAINBOW[i] = Color.HSVToColor(new float[]{(hues[i] % 1f) * 360f, .5f, 1f});
    }

    public GlassClockPill(Context c) {
        super(c);
        setWillNotDraw(false);
        float d = c.getResources().getDisplayMetrics().density;
        stroke = 1.5f * d;   // 细线：看得到但不抢眼
        text = new TextView(c);
        text.setTextColor(0xF2FFFFFF);
        text.setTextSize(20);
        text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        text.setGravity(Gravity.CENTER);
        text.setIncludeFontPadding(false);
        if (android.os.Build.VERSION.SDK_INT >= 21) text.setFontFeatureSettings("tnum");
        text.setPadding(Math.round(20 * d), Math.round(9 * d), Math.round(20 * d), Math.round(10 * d));
        addView(text, new LayoutParams(-2, -2, Gravity.CENTER));
        fill.setColor(0x8C101014);
        hair.setStyle(Paint.Style.STROKE);
        hair.setStrokeWidth(Math.max(1f, .8f * d));
        hair.setColor(0x2EFFFFFF);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(stroke);
        track.setColor(0x14FFFFFF);
        for (Paint p : new Paint[]{line, glow}) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
        }
        line.setStrokeWidth(stroke);
        glow.setStrokeWidth(stroke * 2.4f);
        glow.setAlpha(36);
        line.setAlpha(200);
    }

    public TextView text() { return text; }

    /** 0～1：外圈彩虹走多长 */
    public void setProgress(float p) {
        float v = Math.max(0f, Math.min(1f, p));
        if (Math.abs(v - progress) < .0005f) return;
        progress = v;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float in = stroke * 1.6f;
        box.set(in, in, w - in, h - in);
        float r = box.height() / 2f;
        // 胶囊：顶端正中出发，顺时针一圈
        capsule.reset();
        capsule.moveTo(box.centerX(), box.top);
        capsule.lineTo(box.right - r, box.top);
        capsule.arcTo(new RectF(box.right - 2 * r, box.top, box.right, box.bottom), -90, 180);
        capsule.lineTo(box.left + r, box.bottom);
        capsule.arcTo(new RectF(box.left, box.top, box.left + 2 * r, box.bottom), 90, 180);
        capsule.close();
        measure.setPath(capsule, false);
        rainbow = new SweepGradient(w / 2f, h / 2f, RAINBOW, null);
        sheen.setShader(new LinearGradient(0, box.top, 0, box.bottom,
                new int[]{0x33FFFFFF, 0x0AFFFFFF, 0x00FFFFFF}, new float[]{0f, .45f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        float r = box.height() / 2f;
        if (box.width() > 0) {
            canvas.drawRoundRect(box, r, r, fill);
            canvas.drawRoundRect(box, r, r, sheen);
            canvas.drawRoundRect(box, r, r, hair);
            if (style != 2) canvas.drawPath(capsule, track);
        }
        super.dispatchDraw(canvas);
        if (rainbow == null || progress <= 0f || style == 2) return;
        seg.reset();
        measure.getSegment(0, measure.getLength() * progress, seg, true);
        if (style == 1) {   // 白色进度：一条淡白线，不发光不转
            line.setShader(null); line.setColor(0x99FFFFFF);
            canvas.drawPath(seg, line);
            return;
        }
        line.setColor(0xFFFFFFFF); line.setAlpha(200);
        float deg = ((SystemClock.uptimeMillis() - born) % 8000L) / 8000f * 360f;
        spin.setRotate(deg, getWidth() / 2f, getHeight() / 2f);
        rainbow.setLocalMatrix(spin);
        line.setShader(rainbow);
        glow.setShader(rainbow);
        canvas.drawPath(seg, glow);
        canvas.drawPath(seg, line);
        if (getVisibility() == VISIBLE) postInvalidateDelayed(33);   // 彩虹慢转，约 30 帧
    }
}
