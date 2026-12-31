package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.R;
import ink.pengfei.lvguo.ui.Ui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * TV 端高性能低功耗弹幕视图：
 * 1. 离屏 Bitmap 绘制缓存（首次生成时渲染描边+文本+表情+赞数，每帧仅 drawBitmap 贴图）；
 * 2. 引用计数 + LRU（上限 80 张 / 8 MiB）管理缓存 Bitmap，配合 Item 对象池消除绘制循环 GC；
 * 3. 轨道尾部追赶碰撞检测；帧率跟屏幕刷新同步（电视 60Hz，上游 30fps 节流会让大屏上的弹幕一卡一卡），暂停/离屏/空队列即刻停帧省电。
 */
public class DanmakuView extends View {
    public static final float[] SPEEDS = {0.7f, 1f, 1.4f};
    public static final String[] SPEED_LABELS = {"慢", "标准", "快"};
    public static final int[] SIZES = {18, 22, 28};
    public static final String[] SIZE_LABELS = {"小", "中", "大"};
    public static final int[] ALPHAS = {25, 50, 75, 100};
    /** 显示行数上限：0 = 不限（占满默认弹幕区），其余为最多几行 */
    public static final int[] LINES = {0, 1, 2, 3, 4};
    public static final String[] LINES_LABELS = {"不限", "1 行", "2 行", "3 行", "4 行"};
    /** 显示位置：弹幕块放在弹幕区的顶部 / 中部 / 底部 */
    public static final String[] PLACE_LABELS = {"顶部", "中部", "底部"};
    /** 同屏弹幕上限（固定「正常」档）：超出的先排队，不丢 */
    private static final int ITEM_CAP = 32;
    private static final int MAX_POOL = 64;
    private static final int MAX_BMP_CACHE = 80;
    private static final int MAX_BMP_BYTES = 8 * 1024 * 1024;

    private static final class Segment {
        final String text;
        final Drawable emoji;
        final float width;
        Segment(String text, Drawable emoji, float width) {
            this.text = text;
            this.emoji = emoji;
            this.width = width;
        }
    }

    private static final class CachedBmp {
        final Bitmap bmp;
        final int bytes;
        int refs;
        boolean evicted;
        CachedBmp(Bitmap bmp) {
            this.bmp = bmp;
            this.bytes = bmp.getAllocationByteCount();
        }
        void retain() { refs++; }
        void release() {
            if (refs > 0) refs--;
            if (refs == 0 && evicted && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
        void evict() {
            evicted = true;
            if (refs <= 0 && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static final class Item {
        final List<Segment> segments = new ArrayList<>();
        String cacheKey;
        float x, width, height, textWidth, iconSize, speedFactor = 1f;
        int lane;
        boolean mine;
        long likes;
        String likesText;
        CachedBmp bmpRef;

        void reset() {
            segments.clear();
            cacheKey = null;
            x = 0f;
            width = 0f;
            height = 0f;
            textWidth = 0f;
            iconSize = 0f;
            speedFactor = 1f;
            lane = 0;
            mine = false;
            likes = 0;
            likesText = null;
            if (bmpRef != null) {
                bmpRef.release();
                bmpRef = null;
            }
        }
    }

    private final List<Item> items = new ArrayList<>();
    private final List<Item> pending = new ArrayList<>();
    private final ArrayDeque<Item> itemPool = new ArrayDeque<>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Canvas offCanvas = new Canvas();
    private final Drawable likeIcon;
    private final LinkedHashMap<String, CachedBmp> bmpCache = new LinkedHashMap<>(64, 0.75f, true);
    private int bmpCacheBytes;
    private long lastFrame;
    /** 去重：同一内容 10 秒内只出现一次（对照抖多）。内容 → 上次放行的时刻（uptime 毫秒） */
    private static final long DEDUP_MS = 10_000L;
    private final HashMap<String, Long> lastShown = new HashMap<>();
    private boolean paused;

    public DanmakuView(Context c) {
        super(c);
        setWillNotDraw(false);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(0xCC000000);
        fill.setColor(0xFFFFFFFF);
        likeIcon = c.getDrawable(R.drawable.ic_dm_like);
        applySettings();
    }

    // ------------------------------------------------------------ 设置（持久化）

    public static boolean enabled() { return App.prefs().getBoolean("dm_on", true); }
    public static int speedIndex() { return clamp(App.prefs().getInt("dm_speed", 1), SPEEDS.length); }
    public static int sizeIndex() { return clamp(App.prefs().getInt("dm_size", 1), SIZES.length); }
    public static int alphaIndex() { return clamp(App.prefs().getInt("dm_alpha", 2), ALPHAS.length); }
    public static int linesIndex() { return clamp(App.prefs().getInt("dm_lines", 0), LINES.length); }
    public static int placeIndex() { return clamp(App.prefs().getInt("dm_place", 0), PLACE_LABELS.length); }
    private static int clamp(int v, int n) { return Math.max(0, Math.min(n - 1, v)); }

    public void applySettings() {
        float px = Ui.dp(getContext(), SIZES[sizeIndex()]);
        fill.setTextSize(px);
        stroke.setTextSize(px);
        stroke.setStrokeWidth(Math.max(2f, px / 9f));
        fill.setFakeBoldText(true);
        setAlpha(restAlpha());
        setVisibility(enabled() ? VISIBLE : GONE);
        clearBmpCache();
        for (Item it : items) {
            if (it.bmpRef != null) {
                it.bmpRef.release();
                it.bmpRef = null;
            }
        }
        for (SideItem it : sideItems) it.bmp = null;
        syncSideMode();
        if (!enabled()) clear();
        else if (getHeight() > 0) {
            int maxLanes = lanes();
            for (Iterator<Item> i = items.iterator(); i.hasNext(); ) {
                if (i.next().lane >= maxLanes) i.remove();
            }
        }
        invalidate();
    }

    // ------------------------------------------------------------ 控制

    public void clear() {
        lastShown.clear();
        recycleList(items);
        recycleList(pending);
        clearSide();
        clearBmpCache();
        lastFrame = 0;
        invalidate();
    }

    public void setPaused(boolean value) {
        paused = value;
        lastFrame = 0;
        if (!paused && (!items.isEmpty() || !pending.isEmpty() || !sideItems.isEmpty() || !sidePending.isEmpty())) {
            postInvalidateOnAnimation();
        }
    }

    public int active() { return items.size() + sideItems.size(); }

    @Override
    protected void onDetachedFromWindow() {
        clear();
        itemPool.clear();
        super.onDetachedFromWindow();
    }

    private void recycleList(List<Item> list) {
        for (int i = 0, n = list.size(); i < n; i++) {
            recycleItem(list.get(i));
        }
        list.clear();
    }

    private void recycleItem(Item it) {
        if (it == null) return;
        it.reset();
        if (itemPool.size() < MAX_POOL) itemPool.push(it);
    }

    private Item obtainItem() {
        return itemPool.isEmpty() ? new Item() : itemPool.pop();
    }

    private void clearBmpCache() {
        for (CachedBmp ref : bmpCache.values()) {
            ref.evict();
        }
        bmpCache.clear();
        bmpCacheBytes = 0;
    }

    private void trimBmpCache() {
        Iterator<Map.Entry<String, CachedBmp>> it = bmpCache.entrySet().iterator();
        while (it.hasNext() && (bmpCache.size() > MAX_BMP_CACHE || bmpCacheBytes > MAX_BMP_BYTES)) {
            Map.Entry<String, CachedBmp> e = it.next();
            CachedBmp ref = e.getValue();
            bmpCacheBytes = Math.max(0, bmpCacheBytes - ref.bytes);
            it.remove();
            ref.evict();
        }
    }

    private float lineHeight() { return fill.getTextSize() * 1.55f; }
    /** 默认弹幕区（画面上半部分）能排下的最大行数 */
    private int maxLanes() { return Math.max(1, (int) (getHeight() * 0.42f / lineHeight())); }
    /** 实际轨道数 = 默认区行数，再套「显示行数」上限 */
    private int lanes() {
        int cap = LINES[linesIndex()], max = maxLanes();
        return cap <= 0 ? max : Math.max(1, Math.min(cap, max));
    }
    /**
     * 弹幕块顶边：默认弹幕区是 [top, top + 区高]。块比区矮时，顶部贴区顶，中部居中，底部贴区底。
     * 「不限」时块 = 整区，三个位置没有差别；选了行数上限，位置才有意义。
     */
    private float blockTop(float top) {
        float zone = maxLanes() * lineHeight();
        float free = Math.max(0f, zone - lanes() * lineHeight());
        switch (placeIndex()) {
            case 1: return top + free / 2f;
            case 2: return top + free;
            default: return top;
        }
    }

    /** 发一条弹幕：解析表情并计算尺寸，通过对象池和追赶碰撞检测排入轨道。 */
    public boolean add(String text, long likes, boolean mine) {
        if (!enabled() || getWidth() <= 0 || text == null) return false;
        String clean = text.replaceAll("[\\r\\n]+", " ").trim();
        if (clean.isEmpty()) return false;

        // 10 秒内相同内容去重（自己发的不去）。判重放在拿对象之前，被丢掉的不占池子
        final long nowMs = android.os.SystemClock.uptimeMillis();
        final String dedupKey = normalizeForDedup(clean);
        if (!mine && isRecentDuplicate(dedupKey, nowMs)) return false;

        if (syncSideMode()) {
            boolean queued = addSide(clean, likes, mine);
            if (queued) markShown(dedupKey, nowMs);
            return queued;
        }

        Item it = obtainItem();
        it.likes = Math.max(0, likes);
        it.mine = mine;

        int emojiSize = Math.round(fill.getTextSize() * 1.15f);
        float emojiPad = Ui.dp(getContext(), 2);
        java.util.regex.Matcher m = CommentEmoji.TOKEN.matcher(clean);
        int cursor = 0;
        int charBudget = 36;
        float totalW = 0f;
        while (m.find() && charBudget > 0) {
            if (m.start() > cursor) {
                String part = clean.substring(cursor, m.start()).replaceAll("\\s+", " ");
                if (!part.isEmpty()) {
                    if (part.length() > charBudget) {
                        part = part.substring(0, Math.max(1, charBudget - 1)) + "…";
                        charBudget = 0;
                    } else {
                        charBudget -= part.length();
                    }
                    float w = fill.measureText(part);
                    it.segments.add(new Segment(part, null, w));
                    totalW += w;
                }
            }
            if (charBudget <= 0) {
                cursor = clean.length();
                break;
            }
            String token = m.group();
            Drawable emo = CommentEmoji.drawable(getContext(), token, emojiSize);
            if (emo != null) {
                float w = emojiSize + emojiPad * 2;
                it.segments.add(new Segment(null, emo, w));
                totalW += w;
                charBudget = Math.max(0, charBudget - 2);
            } else {
                String fallback = token.length() > charBudget ? token.substring(0, Math.max(1, charBudget - 1)) + "…" : token;
                float w = fill.measureText(fallback);
                it.segments.add(new Segment(fallback, null, w));
                totalW += w;
                charBudget = Math.max(0, charBudget - fallback.length());
            }
            cursor = m.end();
        }
        if (cursor < clean.length() && charBudget > 0) {
            String tail = clean.substring(cursor).replaceAll("\\s+", " ");
            if (!tail.isEmpty()) {
                if (tail.length() > charBudget) tail = tail.substring(0, Math.max(1, charBudget - 1)) + "…";
                float w = fill.measureText(tail);
                it.segments.add(new Segment(tail, null, w));
                totalW += w;
            }
        }
        if (it.segments.isEmpty() || totalW <= 0f) {
            recycleItem(it);
            return false;
        }

        it.textWidth = totalW;
        it.likesText = it.likes > 0 ? formatLikes(it.likes) : "";
        it.iconSize = it.likes > 0 ? fill.getTextSize() * 0.9f : 0;
        float extra = it.likes > 0 ? Ui.dp(getContext(), 4) + it.iconSize + (it.likesText.isEmpty() ? 0 : Ui.dp(getContext(), 2) + fill.measureText(it.likesText)) : 0;
        it.width = it.textWidth + extra;
        it.height = lineHeight();
        it.cacheKey = Math.round(fill.getTextSize()) + "|" + (mine ? '1' : '0') + "|" + it.likes + "|" + clean;

        float widthFactor = Math.min(0.08f, it.width / Math.max(600f, getWidth()) * 0.16f);
        it.speedFactor = Math.max(0.95f, Math.min(1.05f, 0.96f + widthFactor));

        final int cap = ITEM_CAP;
        if (!mine && items.size() >= cap) {
            if (pending.size() < cap) { pending.add(it); markShown(dedupKey, nowMs); }
            else recycleItem(it);
            return false;
        }
        if (place(it, mine)) {
            markShown(dedupKey, nowMs);
            postInvalidateOnAnimation();
            return true;
        }
        if (pending.size() < cap) { pending.add(it); markShown(dedupKey, nowMs); }
        else recycleItem(it);
        return false;
    }

    /** 去重用的内容键：不分大小写和全半角，去掉所有空白（和抖多同一套规则） */
    static String normalizeForDedup(String text) {
        String t = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!Character.isWhitespace(c)) b.append(c);
        }
        return b.toString();
    }

    private boolean isRecentDuplicate(String key, long nowMs) {
        if (key.isEmpty()) return false;
        Long last = lastShown.get(key);
        return last != null && nowMs - last < DEDUP_MS;
    }

    private void markShown(String key, long nowMs) {
        if (key.isEmpty()) return;
        lastShown.put(key, nowMs);
        if (lastShown.size() > 400) {   // 只留 10 秒内的，防止一集下来越攒越多
            for (Iterator<Map.Entry<String, Long>> i = lastShown.entrySet().iterator(); i.hasNext(); )
                if (nowMs - i.next().getValue() >= DEDUP_MS) i.remove();
        }
    }

    private static String formatLikes(long n) {
        if (n >= 10000) return String.format(Locale.US, "%.1fw", n / 10000.0);
        return String.valueOf(n);
    }

    /** 严格轨道防重叠放置（尾部间距 + 追赶时长检查）；自己发的弹幕轨道全满时才允许叠轨。 */
    private boolean place(Item it, boolean force) {
        int lanes = lanes(), w0 = getWidth();
        if (lanes <= 0 || w0 <= 0) return false;
        if (!force && items.size() >= ITEM_CAP) return false;

        Item[] tailItems = new Item[lanes];
        float[] tailRight = new float[lanes];
        for (int k = 0; k < items.size(); k++) {
            Item cur = items.get(k);
            if (cur.lane < lanes) {
                float right = cur.x + cur.width;
                if (tailItems[cur.lane] == null || right > tailRight[cur.lane]) {
                    tailItems[cur.lane] = cur;
                    tailRight[cur.lane] = right;
                }
            }
        }
        float gap = Ui.dp(getContext(), 28);

        int chosen = -1;
        for (int lane = 0; lane < lanes; lane++) {
            Item prev = tailItems[lane];
            float right = tailRight[lane];
            if (right + gap > w0) continue;
            if (prev != null && it.speedFactor > prev.speedFactor) {
                float catchDist = w0 - right - gap;
                float relSpd = it.speedFactor - prev.speedFactor;
                if (catchDist / Math.max(0.001f, relSpd) < right / Math.max(0.001f, prev.speedFactor)) {
                    continue;
                }
            }
            chosen = lane;
            break;
        }

        if (chosen < 0) {
            if (!force) return false;
            chosen = 0;
            float bestTail = tailRight[0];
            for (int lane = 1; lane < lanes; lane++) {
                if (tailRight[lane] < bestTail) {
                    bestTail = tailRight[lane];
                    chosen = lane;
                }
            }
        }

        boolean wasEmpty = items.isEmpty();
        it.lane = chosen;
        it.x = w0;
        ensureBitmap(it);
        items.add(it);
        if (wasEmpty) lastFrame = 0;
        return true;
    }

    private void ensureBitmap(Item it) {
        if (it.bmpRef != null && !it.bmpRef.bmp.isRecycled()) return;
        CachedBmp hit = bmpCache.get(it.cacheKey);
        if (hit != null && !hit.bmp.isRecycled()) {
            hit.retain();
            it.bmpRef = hit;
            return;
        }
        int pad = Math.max(4, Math.round(stroke.getStrokeWidth() + Ui.dp(getContext(), 2)));
        int bw = Math.max(4, (int) Math.ceil(it.width) + pad * 2);
        int bh = Math.max(4, (int) Math.ceil(it.height) + pad);
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        offCanvas.setBitmap(bmp);

        Paint.FontMetrics fm = fill.getFontMetrics();
        float baselineY = (bh - (fm.descent - fm.ascent)) / 2f - fm.ascent;
        float emojiPad = Ui.dp(getContext(), 2);
        fill.setColor(it.mine ? 0xFF7CF29C : 0xFFFFFFFF);
        float cursorX = pad;
        for (int s = 0, sn = it.segments.size(); s < sn; s++) {
            Segment seg = it.segments.get(s);
            if (seg.emoji != null) {
                int size = seg.emoji.getBounds().width();
                int et = Math.round(baselineY + (fm.ascent + fm.descent - size) / 2f);
                int el = Math.round(cursorX + emojiPad);
                seg.emoji.setBounds(el, et, el + size, et + size);
                seg.emoji.draw(offCanvas);
            } else if (seg.text != null) {
                offCanvas.drawText(seg.text, cursorX, baselineY, stroke);
                offCanvas.drawText(seg.text, cursorX, baselineY, fill);
            }
            cursorX += seg.width;
        }
        if (it.likes > 0) drawLikes(offCanvas, it, pad, baselineY);
        offCanvas.setBitmap(null);

        CachedBmp ref = new CachedBmp(bmp);
        ref.retain();
        bmpCache.put(it.cacheKey, ref);
        bmpCacheBytes += ref.bytes;
        trimBmpCache();
        it.bmpRef = ref;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (syncSideMode()) {
            drawSide(canvas);
            return;
        }
        if (items.isEmpty() && pending.isEmpty()) {
            lastFrame = 0;
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        float dt = lastFrame == 0 || paused ? 0 : Math.min(64, now - lastFrame);
        lastFrame = now;
        float pxPerMs = (getWidth() + Ui.dp(getContext(), 200)) / 9000f * SPEEDS[speedIndex()];
        float line = lineHeight(), top = blockTop(Ui.dp(getContext(), 28));

        for (Iterator<Item> i = items.iterator(); i.hasNext(); ) {
            Item it = i.next();
            it.x -= dt * pxPerMs * it.speedFactor;
            if (it.x + it.width < 0) {
                i.remove();
                recycleItem(it);
                continue;
            }
            if (it.bmpRef == null || it.bmpRef.bmp.isRecycled()) {
                ensureBitmap(it);
            }
            if (it.bmpRef != null && !it.bmpRef.bmp.isRecycled()) {
                canvas.drawBitmap(it.bmpRef.bmp, it.x, top + it.lane * line, bmpPaint);
            }
        }

        if (!pending.isEmpty() && !paused) {
            int budget = Math.max(4, lanes());
            int drained = 0;
            for (Iterator<Item> pi = pending.iterator(); pi.hasNext() && drained < budget; ) {
                Item it = pi.next();
                if (place(it, it.mine)) {
                    pi.remove();
                    drained++;
                } else {
                    break;
                }
            }
        }
        if ((!items.isEmpty() || !pending.isEmpty()) && !paused) {
            postInvalidateOnAnimation();
        }
    }

    private void drawLikes(Canvas canvas, Item it, float startX, float baselineY) {
        if (likeIcon == null || it.iconSize <= 0) return;
        float x = startX + it.textWidth + Ui.dp(getContext(), 4);
        float top = baselineY - fill.getTextSize() * 0.92f;
        int l = (int) x, t = (int) top, r = (int) (x + it.iconSize), b = (int) (top + it.iconSize);
        likeIcon.setBounds(l, t, r, b);
        likeIcon.setTint(it.mine ? 0xFF7CF29C : 0xFFFFFFFF);
        likeIcon.draw(canvas);
        if (!it.likesText.isEmpty()) {
            float tx = r + Ui.dp(getContext(), 2);
            canvas.drawText(it.likesText, tx, baselineY, stroke);
            canvas.drawText(it.likesText, tx, baselineY, fill);
        }
    }

    // ------------------------------------------------------------ 竖屏侧边弹幕

    /** 弹幕样式：自动 = 竖屏剧两侧有空白时用气泡、其余飘入；另外两种选了就一直用，不看横竖屏（同手机版） */
    public static final String[] STYLE_LABELS = {"自动", "顶部飘入", "气泡弹幕"};
    private static final int STYLE_AUTO = 0, STYLE_TOP = 1, STYLE_BUBBLE = 2;
    /** 气泡靠哪边 */
    public static final String[] SIDE_LABELS = {"左侧", "右侧"};
    private static final int SIDE_LEFT = 0;
    /** 气泡最多同时摞几条：0 = 自动，按高度算 */
    public static final int[] BUBBLE_LINES = {0, 3, 5, 7};
    public static final String[] BUBBLE_LINES_LABELS = {"自动", "3 条", "5 条", "7 条"};
    private static final int SIDE_MAX_LINES = 2;
    private static final int SIDE_PENDING_CAP = 8;
    private static final float SIDE_INTERVAL_MS = 900f, SIDE_LIFE_MS = 14_000f;
    private static final float SIDE_WAIT_MS = 5_000f, SIDE_FADE_IN_MS = 220f, SIDE_FADE_OUT_MS = 700f;

    private static final class SideItem {
        String text;
        long likes;
        boolean mine;
        float born;
        Bitmap bmp;
    }

    /** 旧的在前、新的在后；画的时候从底部往上排 */
    private final ArrayList<SideItem> sideItems = new ArrayList<>();
    private final ArrayList<SideItem> sidePending = new ArrayList<>();
    /** 画面单侧的空白宽度（像素），由播放页按视频尺寸告知 */
    private int sideFree;
    private boolean sideActive;
    /** 只在播放时走的时钟：暂停期间弹幕不老化 */
    private float sideClock, sideLastEnter = -SIDE_INTERVAL_MS * 4, sidePush;
    /** 底部被进度条 / 倍速条占掉的高度，气泡平滑让到它上面 */
    private int sideInset;
    private float sideLift;

    public void setBottomInset(int px) {
        if (sideInset == px) return;
        sideInset = px;
        invalidate();
    }

    /** 旧版把「横飞」存在 dm_side=2：没选过样式的，按它换算成「顶部飘入」 */
    public static int styleIndex() {
        return clamp(App.prefs().getInt("dm_style", App.prefs().getInt("dm_side", SIDE_LEFT) == 2 ? STYLE_TOP : STYLE_AUTO), STYLE_LABELS.length);
    }
    public static int bubbleLinesIndex() { return clamp(App.prefs().getInt("dm_lines_bubble", 0), BUBBLE_LINES.length); }
    public static int sideIndex() { int v = App.prefs().getInt("dm_side", SIDE_LEFT); return v == 1 ? 1 : SIDE_LEFT; }

    public void setSideFree(int px) {
        if (sideFree == px) return;
        boolean relayout = sideActive;
        sideFree = px;
        syncSideMode();
        if (relayout && sideActive) for (SideItem it : sideItems) it.bmp = null;
        invalidate();
    }

    /** 弹幕在左侧空白处：不会压到右侧菜单，菜单出现时不用变淡。 */
    public boolean clearOfMenu() { return syncSideMode() && sideIndex() == SIDE_LEFT; }

    /** 侧边单独一套字号：比横飞小，一行能多放几个字 */
    private static final int[] SIDE_SIZES = {14, 17, 21};
    private static final int SIDE_PAD_X = 10, SIDE_OUTER = 20, SIDE_INNER = 12;

    private float sideTextSize() { return Ui.dp(getContext(), SIDE_SIZES[sizeIndex()]); }

    private int freeTextWidth() { return sideFree - Ui.dp(getContext(), SIDE_OUTER + SIDE_INNER + SIDE_PAD_X * 2); }
    /** 画面旁边的空白放得下约 6 个字 */
    private boolean sideFits() { return freeTextWidth() >= sideTextSize() * 6f; }
    /** 没有空白时气泡垫在画面上，那一列占屏宽三成半 */
    private int overlayWidth() { return Math.min(Ui.dp(getContext(), 320), Math.round(getWidth() * 0.36f)); }
    private int sideTextWidth() {
        return sideFits() ? freeTextWidth() : Math.max(Math.round(sideTextSize() * 6f), overlayWidth() - Ui.dp(getContext(), SIDE_PAD_X * 2));
    }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w != ow) for (SideItem it : sideItems) it.bmp = null;
    }

    /** 眼下用的是气泡还是飘入（「自动」会随视频变） */
    public boolean bubbleMode() { return syncSideMode(); }

    /** 平时的不透明度：侧边和横飞都听设置里的。 */
    public float restAlpha() { return ALPHAS[alphaIndex()] / 100f; }

    /** 现在是不是用气泡。飘入和气泡互换时清掉另一套留下的弹幕。 */
    private boolean syncSideMode() {
        int style = styleIndex();
        boolean now = style == STYLE_BUBBLE || (style == STYLE_AUTO && sideFits());
        if (now != sideActive) {
            sideActive = now;
            clear();
        }
        return now;
    }

    private void clearSide() {
        sideItems.clear();
        sidePending.clear();
        sidePush = 0f;
        sideLastEnter = sideClock - SIDE_INTERVAL_MS * 4;
    }

    /** 太密时排队，队伍满了先丢点赞最少的。 */
    private boolean addSide(String text, long likes, boolean mine) {
        SideItem it = new SideItem();
        it.text = text.replaceAll("\\s+", " ");
        it.likes = Math.max(0, likes);
        it.mine = mine;
        it.born = sideClock;
        sidePending.add(it);
        if (sidePending.size() > SIDE_PENDING_CAP) {
            int worst = 0;
            for (int i = 1; i < sidePending.size(); i++)
                if (sideRank(sidePending.get(i)) < sideRank(sidePending.get(worst))) worst = i;
            SideItem dropped = sidePending.remove(worst);
            if (dropped == it) return false;
        }
        postInvalidateOnAnimation();
        return true;
    }

    private static long sideRank(SideItem it) { return it.mine ? Long.MAX_VALUE : it.likes; }

    private void enterNextSide(float speed) {
        for (Iterator<SideItem> i = sidePending.iterator(); i.hasNext(); ) {
            SideItem it = i.next();
            if (!it.mine && sideClock - it.born > SIDE_WAIT_MS) i.remove();
        }
        if (sidePending.isEmpty() || sideClock - sideLastEnter < SIDE_INTERVAL_MS / speed) return;
        int best = 0;
        for (int i = 1; i < sidePending.size(); i++)
            if (sideRank(sidePending.get(i)) > sideRank(sidePending.get(best))) best = i;
        SideItem it = sidePending.remove(best);
        it.born = sideClock;
        it.bmp = renderSide(it);
        sideItems.add(it);
        sidePush += it.bmp.getHeight() + Ui.dp(getContext(), 7);
        sideLastEnter = sideClock;
    }

    private StaticLayout sideLayout(CharSequence text, TextPaint paint) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, sideTextWidth())
                .setIncludePad(false).setLineSpacing(0f, 1.08f).build();
    }

    /** 正文超过两行就缩短，不会把表情代码切成两半。 */
    private CharSequence sideText(SideItem it, TextPaint paint) {
        int emoji = Math.round(paint.getTextSize() * 1.15f);
        String body = it.text;
        while (true) {
            boolean cut = body.length() < it.text.length();
            SpannableStringBuilder s = CommentEmoji.spanned(getContext(), cut ? body + "…" : body, emoji);
            if (body.isEmpty() || sideLayout(s, paint).getLineCount() <= SIDE_MAX_LINES) return s;
            int end = body.offsetByCodePoints(body.length(), -1);
            java.util.regex.Matcher m = CommentEmoji.TOKEN.matcher(body);
            while (m.find()) if (m.start() < end && end < m.end()) end = m.start();
            body = body.substring(0, end);
        }
    }

    /** 一条弹幕一个气泡，一行两行都能看出是同一条。 */
    private Bitmap renderSide(SideItem it) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setTextSize(sideTextSize());
        paint.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        paint.setColor(it.mine ? 0xFF7CF29C : 0xFFFFFFFF);
        StaticLayout layout = sideLayout(sideText(it, paint), paint);
        float w = 1f;
        for (int i = 0; i < layout.getLineCount(); i++) w = Math.max(w, layout.getLineWidth(i));
        int padX = Ui.dp(getContext(), SIDE_PAD_X), padY = Ui.dp(getContext(), 5);
        Bitmap bmp = Bitmap.createBitmap((int) Math.ceil(w) + padX * 2, layout.getHeight() + padY * 2, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint bubble = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 垫在黑边上用实底，垫在画面上透一些
        bubble.setColor(((sideFits() ? 0xE6 : 0x80) << 24) | (it.mine ? 0x243D2C : 0x2C2C30));
        float r = Ui.dp(getContext(), 11);
        c.drawRoundRect(0, 0, bmp.getWidth(), bmp.getHeight(), r, r, bubble);
        c.translate(padX, padY);
        layout.draw(c);
        return bmp;
    }

    /** 新弹幕从底部进来，把旧的往上顶；到顶或停留够久就淡出。没有新弹幕时位置不动。 */
    private void drawSide(Canvas canvas) {
        if (sideItems.isEmpty() && sidePending.isEmpty()) {
            lastFrame = 0;
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        float dt = lastFrame == 0 || paused ? 0 : Math.min(64, now - lastFrame);
        lastFrame = now;
        sideClock += dt;
        float speed = SPEEDS[speedIndex()], life = SIDE_LIFE_MS / speed;
        if (!paused) enterNextSide(speed);
        sidePush *= (float) Math.exp(-dt / 90f);
        if (sidePush < 0.5f) sidePush = 0f;

        float gap = Ui.dp(getContext(), 7), fadeZone = Ui.dp(getContext(), 56);
        // 上方避开剧名、休息倒计时和时钟；新气泡从屏幕底边外冒出来，进度条出现时整摞让到它上面
        sideLift += (sideInset - sideLift) * 0.25f;   // 暂停时也要让，不跟播放时钟走
        if (Math.abs(sideInset - sideLift) < 0.5f) sideLift = sideInset;
        else postInvalidateOnAnimation();
        float topEdge = getHeight() * 0.22f, bottom = getHeight() - Ui.dp(getContext(), 10) - sideLift + sidePush;
        float x = sideIndex() == SIDE_LEFT ? Ui.dp(getContext(), SIDE_OUTER) : sideFits() ? getWidth() - sideFree + Ui.dp(getContext(), SIDE_INNER)
                : getWidth() - Ui.dp(getContext(), SIDE_OUTER) - overlayWidth();
        // 最多摞几条：自动时，黑边上堆到顶，画面上只用屏高三成
        float pitch = sideTextSize() * 1.27f + Ui.dp(getContext(), 10) + gap;
        int cap = BUBBLE_LINES[bubbleLinesIndex()], rank = 0;
        if (cap == 0) cap = sideFits() ? Integer.MAX_VALUE : Math.max(1, (int) ((getHeight() * 0.3f + gap) / pitch));
        for (int i = sideItems.size() - 1; i >= 0; i--) {
            SideItem it = sideItems.get(i);
            if (it.bmp == null) it.bmp = renderSide(it);
            float y = bottom - it.bmp.getHeight(), age = sideClock - it.born;
            boolean over = rank++ >= cap;   // 超出条数的：趁新气泡往上顶这一下淡掉
            if (y <= topEdge || age >= life || (over && (rank > cap + 1 || sidePush <= 0f))) {
                sideItems.remove(i);
                bottom = y - gap;
                continue;
            }
            float a = Math.min(1f, (y - topEdge) / fadeZone);
            a = Math.min(a, Math.min(1f, age / SIDE_FADE_IN_MS));
            a = Math.min(a, Math.min(1f, (life - age) / SIDE_FADE_OUT_MS));
            if (over) a = Math.min(a, sidePush / pitch);
            bmpPaint.setAlpha(Math.round(255 * Math.max(0f, a)));
            canvas.drawBitmap(it.bmp, x, y, bmpPaint);
            bottom = y - gap;
        }
        bmpPaint.setAlpha(255);
        if (paused || (sideItems.isEmpty() && sidePending.isEmpty())) return;
        // 静止时不必满帧重画
        boolean moving = sidePush > 0f;
        for (SideItem it : sideItems) {
            float age = sideClock - it.born;
            if (age < SIDE_FADE_IN_MS || life - age < SIDE_FADE_OUT_MS + 60) { moving = true; break; }
        }
        if (moving) postInvalidateOnAnimation();
        else postInvalidateDelayed(50);
    }
}
