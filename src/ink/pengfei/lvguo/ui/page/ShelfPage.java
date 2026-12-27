package ink.pengfei.lvguo.ui.page;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.img.ImageLoader;
import ink.pengfei.lvguo.media.CompatMediaPlayer;
import ink.pengfei.lvguo.media.StreamingSource;
import ink.pengfei.lvguo.media.VideoDecoderSupport;
import ink.pengfei.lvguo.model.Gear;
import ink.pengfei.lvguo.model.Series;
import ink.pengfei.lvguo.net.Browse;
import ink.pengfei.lvguo.net.OtherSources;
import ink.pengfei.lvguo.net.Repo;
import ink.pengfei.lvguo.store.Store;
import ink.pengfei.lvguo.ui.Page;
import ink.pengfei.lvguo.ui.Ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 电视首页「专辑架」：整屏一排竖盒子（同手机版几何），左右翻盒、停下中间那盒直接静音播放。
 * 遥控：左右 = 翻盒；OK = 播放（看过的从断点接着播）；长按 OK = 详情；下 = 分类条；上 = 顶部菜单栏。
 * 中间那盒正对屏幕（不侧转）：视频平铺在盒面上，电视芯片不用实时画歪的视频。
 */
public final class ShelfPage extends Page {

    public static final String PREF_STYLE = "home_style";
    public static final String STYLE_SHELF = "shelf", STYLE_CLASSIC = "classic";
    private static final String PREF_CATEGORY = "shelf_category";

    public static boolean enabled() {
        // 2.0：所有人首页统一切到专辑架（只切一次，之后用户自己改的照旧）
        android.content.SharedPreferences p = App.prefs();
        if (!p.getBoolean("home_style_migrated_v2", false)) p.edit().putString(PREF_STYLE, STYLE_SHELF).putBoolean("home_style_migrated_v2", true).apply();
        return !STYLE_CLASSIC.equals(p.getString(PREF_STYLE, STYLE_SHELF));
    }

    // ------------------------------------------------------------ 分类（同手机版）

    private static final class Category {
        final String id, title, zone, board;
        Category(String id, String title, String zone, String board) { this.id = id; this.title = title; this.zone = zone; this.board = board; }
    }
    private static final Category[] CATEGORIES = {
            new Category("continue", "继续观看", null, null),
            new Category("favorites", "我的追剧", null, null),
            new Category("hot", "今日热播", "all", "ranklist_hot_play_sc"),
            new Category("foryou", "为你推荐", "all", "ranklist_hot_sc"),
            new Category("new", "新剧上线", "all", "ranklist_new_rank_sc"),
            new Category("must", "口碑必看", "all", "ranklist_must_watch"),
            new Category("search", "大家都在搜", "all", "ranklist_hot_search_sc"),
            new Category("chase", "正在追更", "all", "ranklist_chase_update"),
            new Category("human", "真人剧热播", "human", "human_hot_play"),
            new Category("comic", "漫剧推荐", "comic_series_rank", "comic_series_hot_rank"),
            new Category("ai", "AI剧推荐", "ai_playlet", "ai_playlet_hot_sc"),
            new Category("season", "系列剧新季", "series_album", "series_album_new_rank"),
            new Category("followed", "收藏最多", "all", "ranklist_followed"),
            new Category("prestige", "臻果精选", "all", "ranklist_prestige"),
            // 另外两个片源各一架（board 空 = 它们的默认题材），不再往下细分
            new Category("xifan", "西饭热播", OtherSources.XIFAN, ""),
            new Category("hema", "河马短剧", OtherSources.HEMA, ""),
    };
    /** 取一页：红果按偏移量，西饭 / 河马按页码（next = 0 表示第一页）。 */
    private static Browse.Result fetch(Category c, int next, String session) throws Exception {
        if (!OtherSources.XIFAN.equals(c.zone) && !OtherSources.HEMA.equals(c.zone)) return Browse.rankIn(c.zone, c.board, next, session);
        OtherSources.Page p = OtherSources.browse(c.zone, c.board, Math.max(1, next));
        Browse.Result r = new Browse.Result();
        r.items.addAll(p.items);
        r.next = p.next;
        r.more = p.more;
        android.util.Log.i("ShelfPage", c.id + " page=" + Math.max(1, next) + " got=" + p.items.size() + " more=" + p.more);
        return r;
    }

    private static final Map<String, List<Series>> RANK_CACHE = new HashMap<>();
    /** 每个榜单的续页游标：{next offset, session}；没有更多就不在表里。 */
    private static final Map<String, Object[]> RANK_MORE = new HashMap<>();
    private boolean loadingMore;
    private static final Map<String, Repo.Detail> DETAILS = new HashMap<>();

    // ------------------------------------------------------------ 几何（数值同手机版 ShelfGeo；中间盒不侧转）

    private static final float SIDE = 60f, FIRST = 0.82f, STEP = 0.27f, PERSP = 0.22f, REFL = 0.3f, DEPTH = 0.085f;
    private static final int CASE = 0xFF292929, INK = 0xFF000000;

    // ------------------------------------------------------------ 性能档：精致 / 省电（自动按机器配置 + 实测绘制耗时）

    public static final String PREF_QUALITY = "shelf_quality", PREF_SOUND = "shelf_sound";
    public static final String Q_AUTO = "auto", Q_HIGH = "high", Q_LOW = "low";
    /** 本次运行实测太慢降过档：自动档不再回到精致。 */
    private static boolean measuredSlow;

    /** 自动档按硬件判断：内存 ≥ 2.2GB 且 ≥ 4 核且不是低内存设备 → 精致。 */
    public static boolean hardwareRich(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem >= 2200L * 1024 * 1024 && Runtime.getRuntime().availableProcessors() >= 4 && !am.isLowRamDevice();
        } catch (Throwable e) { return false; }
    }
    public static boolean rich(Context c) {
        String q = App.prefs().getString(PREF_QUALITY, Q_AUTO);
        if (Q_HIGH.equals(q)) return true;
        if (Q_LOW.equals(q)) return false;
        return !measuredSlow && hardwareRich(c);
    }
    /** 设置页显示用：自动档后面带上当前实际档位。 */
    public static String qualityLabel(Context c) {
        String q = App.prefs().getString(PREF_QUALITY, Q_AUTO);
        if (Q_HIGH.equals(q)) return "精致";
        if (Q_LOW.equals(q)) return "省电";
        return "自动（" + (rich(c) ? "精致" : "省电") + "）";
    }
    private boolean richMode;
    private static final int GOLD = 0xFFFFDB99;

    /** 精致档：中间那盒停稳时也侧 12°，露出一丝盒子厚度（同手机版）；省电档正对屏幕，盒面视频不用斜着画。 */
    private float angleOf(float d) {
        float near = Math.max(-1f, Math.min(1f, d));
        float t = Math.min(1f, Math.abs(near) / 0.4f);
        float ease = t * t * (3 - 2 * t);
        float centered = 1 - Math.abs(near);
        float rest = richMode ? -12f * centered * centered : 0f;
        return -(near < 0 ? -ease : ease) * SIDE + rest;
    }
    private static float dimOf(float d) { float a = Math.abs(d); return Math.min(0.45f, Math.min(1f, a) * 0.12f + Math.max(0f, a - 1) * 0.05f); }

    // ------------------------------------------------------------ 状态

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Series> items = new ArrayList<>();
    private final Map<String, Store.Item> history = new HashMap<>();
    private Category category;
    private int target;
    private float position;
    private android.animation.ValueAnimator anim;
    private int loadToken;

    private FrameLayout frame;
    private ShelfView shelf;
    private TextureView video;
    private Surface videoSurface;
    private TextView title, sub, intro, catLabel, counter, empty, up;
    private LinearLayout catBar;
    private final List<TextView> catChips = new ArrayList<>();
    private boolean catOpen;
    private int catSel;
    private boolean okDown, okLong;
    private static Typeface brush;

    // ------------------------------------------------------------ 构建

    @Override protected View build() {
        richMode = rich(ctx);
        frame = new FrameLayout(ctx) {
            @Override protected void onWindowVisibilityChanged(int v) {
                super.onWindowVisibilityChanged(v);
                if (v != VISIBLE) stopPreview(); else if (isShown()) schedulePreview();
            }
        };
        frame.setClipChildren(false);

        shelf = new ShelfView(ctx);
        shelf.setFocusable(true);
        shelf.setFocusableInTouchMode(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) shelf.setDefaultFocusHighlightEnabled(false);
        shelf.setOnFocusChangeListener((v, has) -> { if (has) host.setTopNavOverlay(false); });
        frame.addView(shelf, new FrameLayout.LayoutParams(-1, -1));

        video = new TextureView(ctx);
        video.setAlpha(0f);
        video.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dp(ctx, 4)); }
        });
        video.setClipToOutline(true);
        video.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { videoSurface = new Surface(st); schedulePreview(); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { fitVideo(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { stopPreview(); if (videoSurface != null) videoSurface.release(); videoSurface = null; return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });
        frame.addView(video, new FrameLayout.LayoutParams(1, 1));

        // 片名区（盒子下面居中）
        LinearLayout caption = Ui.column(ctx);
        caption.setGravity(Gravity.CENTER_HORIZONTAL);
        title = Ui.text(ctx, "", 34, GOLD, false);
        title.setTypeface(brush(ctx));
        title.setSingleLine(true); title.setEllipsize(TextUtils.TruncateAt.END);
        title.setShadowLayer(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 2), 0xAA000000);
        caption.addView(title, Ui.lp(-2, -2));
        sub = Ui.text(ctx, "", 14, Ui.TEXT, false);
        sub.setSingleLine(true);
        LinearLayout.LayoutParams sl = Ui.lp(-2, -2); sl.topMargin = Ui.dp(ctx, 2);
        caption.addView(sub, sl);
        intro = Ui.text(ctx, "", 13, Ui.TEXT_2, false);
        intro.setMaxLines(2); intro.setEllipsize(TextUtils.TruncateAt.END); intro.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams il = Ui.lp(Ui.dp(ctx, 560), -2); il.topMargin = Ui.dp(ctx, 6);
        caption.addView(intro, il);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        cl.bottomMargin = Ui.dp(ctx, 72);
        frame.addView(caption, cl);

        // 左上角：果多 logo
        LinearLayout brand = Ui.row(ctx);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = new android.widget.ImageView(ctx);
        logo.setImageResource(ink.pengfei.lvguo.R.drawable.logo_mark);
        brand.addView(logo, Ui.lp(Ui.dp(ctx, 28), Ui.dp(ctx, 28)));
        TextView brandName = Ui.text(ctx, "果多", 18, Ui.TEXT, true);
        brandName.setShadowLayer(Ui.dp(ctx, 4), 0, Ui.dp(ctx, 1), 0x99000000);
        LinearLayout.LayoutParams bnl = Ui.lp(-2, -2); bnl.leftMargin = Ui.dp(ctx, 8);
        brand.addView(brandName, bnl);
        FrameLayout.LayoutParams brl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        brl.topMargin = Ui.dp(ctx, 18); brl.leftMargin = Ui.dp(ctx, 36);
        frame.addView(brand, brl);

        // 底部一行：左「▲ 菜单 · 长按进入详情页」提示 · 中间当前分类（醒目胶囊，▼ 打开分类条）· 右 第几部/共几部
        catLabel = Ui.text(ctx, "", 17, GOLD, true);
        catLabel.setGravity(Gravity.CENTER);
        catLabel.setSingleLine(true);
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(Ui.dp(ctx, 20));
        pill.setColor(0x59000000);
        pill.setStroke(Math.max(1, Ui.dp(ctx, 1)), 0x80FFDB99);
        catLabel.setBackground(pill);
        Ui.padding(catLabel, 20, 0, 18, 0);
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(-2, Ui.dp(ctx, 40), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ll.bottomMargin = Ui.dp(ctx, 18);
        frame.addView(catLabel, ll);

        up = Ui.text(ctx, "▲ 菜单　·　长按进入详情页", 13, Ui.TEXT_3, false);
        up.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams ul = new FrameLayout.LayoutParams(-2, Ui.dp(ctx, 40), Gravity.BOTTOM | Gravity.START);
        ul.bottomMargin = Ui.dp(ctx, 18); ul.leftMargin = Ui.dp(ctx, 40);
        frame.addView(up, ul);
        counter = Ui.text(ctx, "", 13, Ui.TEXT_3, false);
        counter.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams ctl = new FrameLayout.LayoutParams(-2, Ui.dp(ctx, 40), Gravity.BOTTOM | Gravity.END);
        ctl.bottomMargin = Ui.dp(ctx, 18); ctl.rightMargin = Ui.dp(ctx, 40);
        frame.addView(counter, ctl);

        empty = Ui.text(ctx, "", 16, Ui.TEXT_2, false);
        empty.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        el.bottomMargin = Ui.dp(ctx, 80);
        frame.addView(empty, el);

        catBar = Ui.row(ctx);
        catBar.setGravity(Gravity.CENTER_VERTICAL);
        catBar.setBackground(Ui.glass(ctx, 26));
        Ui.padding(catBar, 8, 6, 8, 6);
        for (Category c : CATEGORIES) {
            TextView chip = Ui.text(ctx, c.title, 14, Ui.TEXT_2, false);
            chip.setSingleLine(true); chip.setGravity(Gravity.CENTER);
            Ui.padding(chip, 14, 0, 14, 0);
            LinearLayout.LayoutParams p = Ui.lp(-2, Ui.dp(ctx, 34)); p.leftMargin = p.rightMargin = Ui.dp(ctx, 2);
            catBar.addView(chip, p);
            catChips.add(chip);
        }
        android.widget.HorizontalScrollView catScroll = new android.widget.HorizontalScrollView(ctx);
        catScroll.setHorizontalScrollBarEnabled(false);
        catScroll.setFocusable(false);
        catScroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        catScroll.addView(catBar, new FrameLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bl.bottomMargin = Ui.dp(ctx, 14); bl.leftMargin = bl.rightMargin = Ui.dp(ctx, 120);
        frame.addView(catScroll, bl);
        catScroll.setVisibility(View.GONE);
        catBar.setTag(catScroll);

        String saved = App.prefs().getString(PREF_CATEGORY, "");
        Category pick = null;
        for (Category c : CATEGORIES) if (c.id.equals(saved)) pick = c;
        if (pick == null) pick = Store.history().isEmpty() ? CATEGORIES[2] : CATEGORIES[0];
        selectCategory(pick, false);
        return frame;
    }

    private static Typeface brush(Context c) {
        if (brush == null) {
            try { brush = Typeface.createFromAsset(c.getAssets(), "fonts/mashanzheng.ttf"); }
            catch (Throwable e) { brush = Typeface.DEFAULT_BOLD; }
        }
        return brush;
    }

    // ------------------------------------------------------------ 数据

    private void selectCategory(Category c, boolean remember) {
        category = c;
        if (remember) App.prefs().edit().putString(PREF_CATEGORY, c.id).apply();
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(c.title);
        int at = sb.length();
        sb.append("   ▼ 切换");
        sb.setSpan(new android.text.style.ForegroundColorSpan(0x99FFFFFF), at, sb.length(), 0);
        sb.setSpan(new android.text.style.AbsoluteSizeSpan(13, true), at, sb.length(), 0);
        sb.setSpan(new android.text.style.StyleSpan(Typeface.NORMAL), at, sb.length(), 0);
        catLabel.setText(sb);
        stopPreview();
        final int token = ++loadToken;
        if (c.zone == null) { showItems(libraryItems(c), true); return; }
        List<Series> cached;
        synchronized (RANK_CACHE) { cached = RANK_CACHE.get(c.id); }
        if (cached != null) { showItems(cached, true); return; }
        showItems(new ArrayList<>(), true);
        empty.setText("正在加载…");
        App.io().execute(() -> {
            List<Series> got = new ArrayList<>();
            String session = UUID.randomUUID().toString();
            try {
                Browse.Result r = fetch(c, 0, session);
                got.addAll(r.items);
                synchronized (RANK_CACHE) {
                    if (r.more && !r.items.isEmpty()) RANK_MORE.put(c.id, new Object[]{r.next > 0 ? r.next : r.items.size(), TextUtils.isEmpty(r.session) ? session : r.session});
                    else RANK_MORE.remove(c.id);
                }
            } catch (Exception ignored) { }
            if (!got.isEmpty()) synchronized (RANK_CACHE) { RANK_CACHE.put(c.id, new ArrayList<>(got)); }
            main.post(() -> { if (token == loadToken && root != null) showItems(got, true); });
        });
    }

    /** 连着几页全是重复的 */
    private int dupPages;

    /** 离末尾还剩 8 盒就续下一页，接在架子尾巴上，不动当前位置。 */
    private void maybeLoadMore() {
        final Category c = category;
        if (c == null || c.zone == null || loadingMore || items.size() - 1 - target > 8) return;
        final Object[] cur;
        synchronized (RANK_CACHE) { cur = RANK_MORE.get(c.id); }
        if (cur == null) return;
        loadingMore = true;
        final int token = loadToken;
        App.io().execute(() -> {
            List<Series> got = new ArrayList<>();
            Object[] nextState = null;
            try {
                Browse.Result r = fetch(c, (Integer) cur[0], (String) cur[1]);
                got.addAll(r.items);
                if (r.more && !r.items.isEmpty()) nextState = new Object[]{r.next > (Integer) cur[0] ? r.next : (Integer) cur[0] + r.items.size(), TextUtils.isEmpty(r.session) ? cur[1] : r.session};
            } catch (Exception e) { android.util.Log.w("ShelfPage", "more failed: " + e); }
            final Object[] ns = nextState;
            final boolean failed = got.isEmpty() && ns == null;
            main.post(() -> {
                loadingMore = false;
                if (token != loadToken || root == null || category != c) return;
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (Series x : items) seen.add(x.seriesId);
                List<Series> fresh = new ArrayList<>();
                for (Series x : got) if (x.seriesId != null && seen.add(x.seriesId)) fresh.add(x);
                synchronized (RANK_CACHE) {
                    if (ns != null) RANK_MORE.put(c.id, ns); else if (!failed) RANK_MORE.remove(c.id);
                    List<Series> cached = RANK_CACHE.get(c.id);
                    if (cached != null) cached.addAll(fresh);
                }
                if (fresh.isEmpty()) {
                    // 整页都是已有的：接着要下一页，连着 5 页都没新的就先停，等下次翻盒再要
                    if (ns != null && ++dupPages < 5) maybeLoadMore(); else dupPages = 0;
                    return;
                }
                dupPages = 0;
                items.addAll(fresh);
                renderCaption();
                shelf.invalidate();
                maybeLoadMore();   // 这页全是重复的也接着往后要
            });
        });
    }

    private List<Series> libraryItems(Category c) {
        List<Series> out = new ArrayList<>();
        List<Store.Item> rows = "continue".equals(c.id) ? Store.history() : Store.favorites();
        for (Store.Item it : rows) {
            Series s = new Series();
            s.seriesId = it.seriesId; s.title = it.title; s.cover = Store.bestCover(it.seriesId, it.cover); s.episodeCount = it.episodeCount;
            out.add(s);
        }
        return out;
    }

    /** 继续观看排第一的那部：看完退回来发现换了，就停到新的第一个（同手机版） */
    private String continueFirst;

    private void showItems(List<Series> list, boolean reset) {
        String keep = !reset && target < items.size() ? items.get(target).seriesId : null;
        if ("continue".equals(category.id) && !list.isEmpty()) {
            String first = list.get(0).seriesId;
            if (continueFirst != null && !continueFirst.equals(first)) keep = null;
            continueFirst = first;
        }
        items.clear(); items.addAll(list);
        history.clear();
        for (Store.Item it : Store.history()) if (it.seriesId != null && !history.containsKey(it.seriesId)) history.put(it.seriesId, it);
        int at = 0;
        if (keep != null) for (int i = 0; i < items.size(); i++) if (keep.equals(items.get(i).seriesId)) at = i;
        if (anim != null) anim.cancel();
        target = at; position = at;
        empty.setText(items.isEmpty() ? ("continue".equals(category.id) ? "还没有看过的剧" : "favorites".equals(category.id) ? "还没有追的剧" : "这一架是空的") : "");
        shelf.invalidate();
        onSettled();
    }

    private final Store.Listener libraryListener = () -> main.post(() -> {
        if (root == null || category == null || category.zone != null) return;
        showItems(libraryItems(category), false);
    });

    // ------------------------------------------------------------ 翻盒

    private void moveTo(int to) {
        if (items.isEmpty()) return;
        to = Math.max(0, Math.min(items.size() - 1, to));
        if (to == target && position == to) return;
        target = to;
        stopPreview();
        if (anim != null) anim.cancel();
        final float from = position;
        anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(260);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        final int dest = to;
        anim.addUpdateListener(a -> { position = from + (dest - from) * a.getAnimatedFraction(); shelf.invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) { if (!cancelled) { position = dest; shelf.invalidate(); onSettled(); } }
        });
        anim.start();
        renderCaption();
        maybeLoadMore();
    }

    /** 停住：更新片名、背景、补详情，开始盒面片段。 */
    private void onSettled() {
        renderCaption();
        if (items.isEmpty()) return;
        Series s = items.get(target);
        host.setCoverBackground(s.cover);
        fillDetail(s);
        ink.pengfei.lvguo.media.PlaybackWarmup.schedule(s.seriesId);
        schedulePreview();
        maybeLoadMore();
    }

    private void renderCaption() {
        counter.setText(items.isEmpty() ? "" : "第 " + (target + 1) + " 部 / 共 " + items.size() + " 部");
        if (items.isEmpty()) { title.setText(""); sub.setText(""); intro.setText(""); return; }
        Series s = items.get(target);
        title.setText(s.title == null ? "" : s.title);
        Repo.Detail d;
        synchronized (DETAILS) { d = DETAILS.get(s.seriesId); }
        Store.Item h = history.get(s.seriesId);
        int total = s.episodeCount > 0 ? s.episodeCount : d != null ? d.episodes.size() : 0;
        List<String> parts = new ArrayList<>();
        if (h != null && h.lastEpisode > 0) parts.add("看到第 " + h.lastEpisode + " 集");
        if (total > 0) parts.add("共 " + total + " 集");
        String heat = d != null && !TextUtils.isEmpty(d.heatText) ? d.heatText : s.playText();
        if (!TextUtils.isEmpty(heat)) parts.add(heat);
        String cat = Browse.categoryNames(s.category);
        if (!TextUtils.isEmpty(cat)) parts.add(cat.replace(",", " · "));
        sub.setText(TextUtils.join("  ·  ", parts));
        String text = s.intro != null && !s.intro.trim().isEmpty() ? s.intro : d != null ? d.intro : "";
        intro.setText(text == null ? "" : text.trim().replace('\n', ' '));
    }

    private void fillDetail(final Series s) {
        final String id = s.seriesId;
        if (id == null) return;
        synchronized (DETAILS) { if (DETAILS.containsKey(id)) return; }
        App.io().execute(() -> {
            try {
                Repo.Detail d = Repo.detail(id);
                synchronized (DETAILS) { DETAILS.put(id, d); }
                main.post(() -> { if (!items.isEmpty() && id.equals(items.get(target).seriesId)) renderCaption(); });
            } catch (Exception ignored) { }
        });
    }

    // ------------------------------------------------------------ 盒面片段（停下就播，静音）

    private int previewToken;
    private CompatMediaPlayer player;
    private StreamingSource source;
    private Runnable pending;
    private int videoW, videoH;

    private void schedulePreview() {
        if (pending != null) main.removeCallbacks(pending);
        if (items.isEmpty() || !App.prefs().getBoolean("home_preview", true)) return;
        final int my = ++previewToken;
        // 停稳一下再取片：连按翻盒时不为每一盒都去拉片源
        pending = () -> startPreview(my);
        main.postDelayed(pending, 120);
    }

    private long previewAsked;
    private void startPreview(final int my) { startPreview(my, 0); }
    private void startPreview(final int my, final int attempt) {
        if (attempt == 0) previewAsked = android.os.SystemClock.uptimeMillis();
        if (my != previewToken || videoSurface == null || root == null || !root.isShown() || host.isOverlayOpen()) return;
        if (anim != null && anim.isRunning()) return;
        final Series s = items.get(target);
        final Store.Item h = history.get(s.seriesId);
        App.io().execute(() -> {
            StreamingSource src = null;
            try {
                String vid = h != null && !TextUtils.isEmpty(h.vid) ? h.vid : s.firstVid;
                if (TextUtils.isEmpty(vid)) {
                    Repo.Detail d;
                    synchronized (DETAILS) { d = DETAILS.get(s.seriesId); }
                    if (d == null) { d = Repo.detail(s.seriesId); synchronized (DETAILS) { DETAILS.put(s.seriesId, d); } }
                    if (d.episodes.isEmpty()) return;
                    vid = d.episodes.get(0).vid;
                }
                if (my != previewToken) return;
                List<Gear> gears = VideoDecoderSupport.compatible(Repo.play(vid, Repo.DEVICE_LEVEL_H265));
                Gear g = Repo.pickGear(gears, "540p", 540);
                if (g == null) g = Repo.pickGear(gears, null, 720);
                if (g == null || my != previewToken) return;
                src = new StreamingSource(g);
                final StreamingSource ready = src; src = null;
                final String mediaId = vid;
                final long resume = h != null && h.positionMs > 0 && (h.durationMs <= 0 || h.positionMs < h.durationMs - 3000) ? h.positionMs : 0;
                main.post(() -> attach(ready, mediaId, resume, my));
            } catch (Throwable e) {
                android.util.Log.w("ShelfPreview", "skipped: " + e);
                // 片源偶发读取失败（分段拉不到）：同一盒还停着就再试一次，不让盒面一直是封面
                if (attempt < 1) main.postDelayed(() -> startPreview(my, attempt + 1), 400);
            } finally {
                if (src != null) src.close();
            }
        });
    }

    private void attach(StreamingSource src, String mediaId, long resume, int my) {
        if (my != previewToken || videoSurface == null || root == null || !root.isShown()) { src.close(); return; }
        // 片源拉回来时如果又在翻盒（或旧解码器还没放掉），等停稳再起播：翻盒过程中只画盒子，不解码
        if ((anim != null && anim.isRunning()) || !doomed.isEmpty()) {
            if (!doomed.isEmpty() && (anim == null || !anim.isRunning())) { main.removeCallbacks(reaper); reaper.run(); }
            else { main.postDelayed(() -> attach(src, mediaId, resume, my), 120); return; }
        }
        android.util.Log.i("ShelfPreview", "source ready +" + (android.os.SystemClock.uptimeMillis() - previewAsked) + "ms");
        releasePlayer();
        try {
            final CompatMediaPlayer p = new CompatMediaPlayer(ctx);
            player = p; source = src;
            previewSeries = items.isEmpty() ? null : items.get(target).seriesId; previewVid = mediaId; previewStart = resume; previewStarted = false;
            p.setVideoSurface(videoSurface);
            p.setOnInfoListener((mp, what, extra) -> {
                if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && player == p) {
                    android.util.Log.i("ShelfPreview", "first frame +" + (android.os.SystemClock.uptimeMillis() - previewAsked) + "ms");
                    previewStarted = true;
                    // 首帧出来再放声音（同手机版默认出声，设置里可关）
                    if (App.prefs().getBoolean(PREF_SOUND, true)) p.setVolume(1f, 1f);
                    showVideo();
                }
                return false;
            });
            p.setOnVideoSizeChangedListener((mp, w, hh) -> { if (player == p && w > 0 && hh > 0) { videoW = w; videoH = hh; shelf.placeVideo(); fitVideo(); if (previewStarted) showVideo(); } });
            p.setOnCompletionListener(mp -> { if (player == p) stopPreview(); });
            p.setOnErrorListener((mp, w, e) -> { if (player == p) stopPreview(); return true; });
            p.setDataSource(src, mediaId);
            if (resume > 0) p.setInitialPosition(resume);
            p.prepareAsync();   // 先静音起播，首帧出来再开声音
        } catch (Throwable e) {
            android.util.Log.w("ShelfPreview", "attach failed: " + e);
            stopPreview();
        }
    }

    /** 首帧出来：横屏画面先把盒子展开再淡入，竖屏直接淡入。 */
    private void showVideo() {
        boolean land = shelf.landscape();
        shelf.setOpen(previewSeries, land);
        video.animate().cancel();
        video.animate().alpha(1f).setStartDelay(land ? 200 : 0).setDuration(300).start();
    }

    /** 画面按盒面裁切铺满（不拉伸）。 */
    private void fitVideo() {
        int w = video.getWidth(), h = video.getHeight();
        if (w <= 0 || h <= 0 || videoW <= 0 || videoH <= 0) return;
        float view = w / (float) h, vid = videoW / (float) videoH;
        Matrix m = new Matrix();
        if (vid < view) m.setScale(1f, view / vid, w / 2f, h / 2f);
        else m.setScale(vid / view, 1f, w / 2f, h / 2f);
        video.setTransform(m);
    }

    /** 盒面预览正在放哪部、哪一集、从哪开始，点进去时接着这个位置播。 */
    private String previewSeries, previewVid;
    private long previewStart;
    private boolean previewStarted;

    /** 预览当前播到的毫秒数；没在放这部就返回 -1。 */
    private long previewPosition(String seriesId) {
        CompatMediaPlayer p = player;
        if (p == null || seriesId == null || !seriesId.equals(previewSeries)) return -1;
        if (!previewStarted) return previewStart;
        try { long ms = p.getCurrentPosition(); return ms > 0 ? ms : previewStart; } catch (Throwable e) { return -1; }
    }

    private void stopPreview() {
        previewToken++;
        if (pending != null) { main.removeCallbacks(pending); pending = null; }
        if (video != null) { video.animate().cancel(); video.setAlpha(0f); }
        if (shelf != null) shelf.setOpen(null, false);
        releasePlayer();
    }

    private void releasePlayer() {
        final CompatMediaPlayer p = player; player = null;
        final StreamingSource s = source; source = null;
        videoW = videoH = 0;
        if (p == null && s == null) return;
        // 播放器只能在主线程操作。按键当下只静音+暂停（很轻，画面和声音立刻停），
        // 真正 reset/release 要等解码器停下、低配电视上上百毫秒：等翻盒动画全部停稳再做，翻盒过程中不碰解码器
        if (p != null) try { p.setVolume(0f, 0f); p.pause(); } catch (Throwable ignored) { }
        doomed.add(new Object[]{p, s});
        main.removeCallbacks(reaper);
        main.postDelayed(reaper, 300);
    }
    private final List<Object[]> doomed = new ArrayList<>();
    private final Runnable reaper = new Runnable() {
        @Override public void run() {
            if (anim != null && anim.isRunning()) { main.postDelayed(this, 200); return; }
            List<Object[]> now = new ArrayList<>(doomed); doomed.clear();
            for (Object[] o : now) {
                CompatMediaPlayer p = (CompatMediaPlayer) o[0];
                StreamingSource s = (StreamingSource) o[1];
                if (p != null) try { p.reset(); p.release(); } catch (Throwable ignored) { }
                if (s != null) s.close();
            }
        }
    };

    // ------------------------------------------------------------ 打开

    private void play() {
        if (items.isEmpty()) return;
        Series s = items.get(target);
        final long previewAt = previewPosition(s.seriesId);   // 盒面看到哪，点进去就从哪接着播
        final String previewAtVid = previewVid;
        stopPreview();
        Store.Item item = history.get(s.seriesId);
        Intent i = new Intent(host, ink.pengfei.lvguo.PlayerActivity.class);
        i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_SERIES, s.seriesId);
        i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_TITLE, s.title);
        if (s.cover != null) i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_COVER, s.cover);
        if (item != null) {
            i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_INDEX, item.episodeIndex);
            if (!TextUtils.isEmpty(item.vid)) {
                i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_VID, item.vid);
                i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_EPISODE_NO, item.lastEpisode);
            }
            int pos = item.positionMs;
            if (item.durationMs > 0 && pos >= item.durationMs - 1500) pos = 0;
            if (previewAt >= 0 && (TextUtils.isEmpty(item.vid) || item.vid.equals(previewAtVid))) pos = (int) previewAt;
            i.putExtra("position_ms", pos);
        } else {
            i.putExtra(ink.pengfei.lvguo.PlayerActivity.EXTRA_INDEX, 0);
            if (previewAt > 0) i.putExtra("position_ms", (int) previewAt);
        }
        host.releaseForExternalPlayback();
        host.startActivity(i);
    }

    private void openDetail() {
        if (items.isEmpty()) return;
        stopPreview();
        host.openDetail(items.get(target));
    }

    // ------------------------------------------------------------ 分类条（下键）

    private void openCategories() {
        catOpen = true;
        catSel = 0;
        for (int i = 0; i < CATEGORIES.length; i++) if (CATEGORIES[i] == category) catSel = i;
        View scroll = (View) catBar.getTag();
        scroll.setVisibility(View.VISIBLE);
        catLabel.setVisibility(View.INVISIBLE);
        up.setVisibility(View.INVISIBLE); counter.setVisibility(View.INVISIBLE);
        Ui.enter(scroll, 0, 18, 200);
        paintChips();
    }

    private void closeCategories() {
        catOpen = false;
        ((View) catBar.getTag()).setVisibility(View.GONE);
        catLabel.setVisibility(View.VISIBLE);
        up.setVisibility(View.VISIBLE); counter.setVisibility(View.VISIBLE);
    }

    private void paintChips() {
        for (int i = 0; i < catChips.size(); i++) {
            TextView t = catChips.get(i);
            boolean sel = i == catSel, cur = CATEGORIES[i] == category;
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(Ui.dp(ctx, 17));
            bg.setColor(sel ? 0xFFFFFFFF : cur ? 0x33FFFFFF : 0x00000000);
            t.setBackground(bg);
            t.setTextColor(sel ? 0xFF111111 : cur ? Ui.TEXT : Ui.TEXT_2);
            t.setTypeface(Typeface.defaultFromStyle(sel || cur ? Typeface.BOLD : Typeface.NORMAL));
        }
        final TextView t = catChips.get(catSel);
        final android.widget.HorizontalScrollView sc = (android.widget.HorizontalScrollView) catBar.getTag();
        sc.post(() -> sc.smoothScrollTo(Math.max(0, t.getLeft() - (sc.getWidth() - t.getWidth()) / 2), 0));
    }

    // ------------------------------------------------------------ 按键（RootActivity 转发）

    /** 焦点在专辑架上时接管遥控器；返回 true = 已处理。 */
    public boolean handleKey(KeyEvent e) {
        if (root == null || !shelf.hasFocus()) return false;
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (catOpen) {
            if (!down) return ok || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN;
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT: if (catSel > 0) { catSel--; paintChips(); } return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: if (catSel < CATEGORIES.length - 1) { catSel++; paintChips(); } return true;
                case KeyEvent.KEYCODE_DPAD_UP: closeCategories(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: return true;
                default:
                    if (ok) {
                        if (e.getRepeatCount() == 0) { Category c = CATEGORIES[catSel]; closeCategories(); if (c != category) selectCategory(c, true); }
                        return true;
                    }
                    return false;
            }
        }
        if (ok) {
            if (down) {
                if (e.getRepeatCount() == 0) { okDown = true; okLong = false; }
                else if (okDown && !okLong && (e.isLongPress() || e.getRepeatCount() >= 1 && (e.getEventTime() - e.getDownTime()) >= 400)) { okLong = true; openDetail(); }
            } else if (okDown) {
                okDown = false;
                if (!okLong) play();
            }
            return true;
        }
        if (!down) return k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT: moveTo(target - 1); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: moveTo(target + 1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: openCategories(); return true;
            case KeyEvent.KEYCODE_DPAD_UP: host.setTopNavOverlay(true); host.focusTopNav(); return true;
            default: return false;
        }
    }

    // ------------------------------------------------------------ 生命周期

    @Override public void focusFirst() { if (shelf != null) shelf.requestFocus(); }

    @Override public boolean onBack() {
        if (catOpen) { closeCategories(); return true; }
        if (shelf != null && !shelf.hasFocus()) { focusFirst(); return true; }
        return false;
    }

    private boolean listening;
    @Override public void onShow() {
        if (!listening) { listening = true; Store.listen(libraryListener); }
        if (category != null && category.zone == null) showItems(libraryItems(category), false);
        else { history.clear(); for (Store.Item it : Store.history()) if (it.seriesId != null && !history.containsKey(it.seriesId)) history.put(it.seriesId, it); onSettled(); }
    }

    @Override public void onHide() { stopPreview(); closeCategories(); }

    // ------------------------------------------------------------ 绘制

    private final class ShelfView extends View {
        private final Matrix m = new Matrix(), local = new Matrix();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Map<String, Bitmap> covers = new HashMap<>();
        private final java.util.Set<String> asked = new java.util.HashSet<>();

        ShelfView(Context c) { super(c); text.setColor(Ui.TEXT_2); text.setTextAlign(Paint.Align.CENTER); }

        private float boxH() { return Math.min(getHeight() * 0.54f, getWidth() * 0.4f / 0.75f); }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            placeVideo();
        }

        /** 盒面视频对齐中间那盒：横竖盒大小不同，都站在同一条底线上。 */
        void placeVideo() {
            if (getWidth() == 0) return;
            float full = boxH(), base = full * 0.75f;
            boolean land = landscape();
            float w = land ? base * LAND_W : base, h = land ? w / LAND_RATIO : full;
            int vw = Math.round(w), vh = Math.round(h), vl = Math.round(getWidth() / 2f - w / 2f);
            int top = Math.round(Ui.dp(ctx, 34) + full - h);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
            if (lp.width != vw || lp.height != vh || lp.leftMargin != vl || lp.topMargin != top) {
                lp.width = vw; lp.height = vh; lp.leftMargin = vl; lp.topMargin = top;
                video.setLayoutParams(lp);
            }
            // 精致档：盒面视频跟中间那盒一起侧 12°（旋转设在 TextureView 自身上，不套离屏图层，免得闪黑）
            video.setPivotX(vw / 2f);
            video.setPivotY(vh - full / 2f);   // 透视的视平线和画出来的盒子一致
            video.setCameraDistance(w / PERSP / 72f * getResources().getDisplayMetrics().density * 160f);
            video.setRotationY(richMode ? angleOf(0f) : 0f);
        }

        // ---------------- 盒形：封面都是竖图，平时一律竖盒；中间那盒放出横屏画面时展开成横盒，停播或翻走收回
        private static final float LAND_W = 1.65f, LAND_RATIO = 16f / 9f;
        private String openId;
        private float open;   // 0 竖盒 … 1 横盒
        private android.animation.ValueAnimator openAnim;
        private boolean landscape() { return videoW > videoH * 1.15f; }
        void setOpen(String id, boolean on) {
            if (on ? id == null || id.equals(openId) && openTo == 1f : openId == null || openTo == 0f) return;
            if (openAnim != null) openAnim.cancel();
            if (on && !id.equals(openId)) { openId = id; open = 0f; }
            openTo = on ? 1f : 0f;
            openAnim = android.animation.ValueAnimator.ofFloat(open, openTo);
            openAnim.setDuration(on ? 280 : 200);
            openAnim.setInterpolator(new DecelerateInterpolator(1.6f));
            openAnim.addUpdateListener(a -> { open = (float) a.getAnimatedValue(); invalidate(); });
            openAnim.start();
        }
        private float openTo;
        private float openOf(int i) { return open > 0f && openId != null && openId.equals(items.get(i).seriesId) ? open : 0f; }
        private float widthOf(int i) { return gw * (1 + (LAND_W - 1) * openOf(i)); }

        /** 第 c 盒居中时，第 i 盒中心离屏幕中心多远。侧盒按外沿等距排，宽盒不会把后面的窄盒整个挡住。 */
        private float restX(int c, int i) {
            if (i == c || c < 0 || c >= items.size()) return 0;
            int dir = i > c ? 1 : -1;
            float outer = widthOf(c) / 2 + gw * (FIRST - 0.75f) + widthOf(c + dir) / 2 + (Math.abs(i - c) - 1) * STEP * gw;
            return dir * (outer - widthOf(i) / 4);
        }
        private float xAt(int i) {
            int k = (int) Math.floor(position);
            float f = position - k;
            if (f < 0.0001f || k + 1 >= items.size()) return restX(k, i);
            if (i == k) return restX(k + 1, i) * (float) Math.pow(f, 1.3f);
            if (i == k + 1) return restX(k, i) * (float) Math.pow(1 - f, 1.3f);
            return restX(k, i) * (1 - f) + restX(k + 1, i) * f;
        }
        /** 切到第 i 盒的尺寸和位置，后面的投影、盒面、书脊都按它画。 */
        private void use(int i) {
            bw = widthOf(i); bh = gh + (gw * LAND_W / LAND_RATIO - gh) * openOf(i); bx = xAt(i);
        }

        private Bitmap cover(Series s) {
            String url = s.cover;
            if (url == null || url.isEmpty()) return null;
            Bitmap b = covers.get(url);
            if (b != null) return b;
            if (asked.add(url)) {
                ImageLoader.bitmap(url, Math.round(boxH() * 0.75f), bm -> { covers.put(url, bm); if (covers.size() > 60) trim(); invalidate(); });
            }
            return null;
        }

        private void trim() {
            java.util.Set<String> keep = new java.util.HashSet<>();
            for (int i = Math.max(0, target - 12); i < Math.min(items.size(), target + 13); i++) keep.add(items.get(i).cover);
            covers.keySet().retainAll(keep);
            asked.retainAll(keep);
        }

        // ---------------- 3D 投影（同手机版 ShelfGeo.project：先绕竖轴转，再按 PERSP/w 透视）
        private float gw, gh, gcx, gcy;   // 竖盒尺寸（排位基准）和视平线
        private float bw, bh, bx;         // 正在画的这一盒
        private final float[] src = new float[8], dst = new float[8];
        private final Matrix quad = new Matrix();
        private final android.graphics.Path path = new android.graphics.Path();

        private void project(float d, float x, float y, float z, float[] out, int at) {
            double a = Math.toRadians(angleOf(d));
            float c = (float) Math.cos(a), s = (float) Math.sin(a);
            float xr = x * c + z * s, zr = -x * s + z * c;
            float wh = 1 - PERSP * zr / bw;
            out[at] = gcx + bx + xr / wh;
            out[at + 1] = gcy + y / wh;
        }
        /** 本地矩形 (0,0)-(lw,lh) 贴到 dst 四点上。 */
        private void toQuad(float lw, float lh) {
            src[0] = 0; src[1] = 0; src[2] = lw; src[3] = 0; src[4] = lw; src[5] = lh; src[6] = 0; src[7] = lh;
            quad.setPolyToPoly(src, 0, dst, 0, 4);
        }
        private void coverQuad(float d, boolean mirror, float axis) {
            float top = gh / 2 - bh, bottom = gh / 2;
            project(d, -bw / 2, top, 0, dst, 0);
            project(d, bw / 2, top, 0, dst, 2);
            project(d, bw / 2, bottom, 0, dst, 4);
            project(d, -bw / 2, bottom, 0, dst, 6);
            if (mirror) for (int i = 1; i < 8; i += 2) dst[i] = 2 * axis - dst[i];
            toQuad(bw, bh);
        }

        private final Map<Bitmap, BitmapShader> faceShaders = new java.util.WeakHashMap<>();
        private final Map<Bitmap, float[]> faceSizes = new java.util.WeakHashMap<>();
        private BitmapShader shaderFor(Bitmap b, float w, float h) {
            // 正面最常用：同一张封面同尺寸就复用着色器，免得每帧每盒 new 一个
            float[] sz = faceSizes.get(b);
            BitmapShader hit = faceShaders.get(b);
            if (hit != null && sz != null && sz[0] == w && sz[1] == h) return hit;
            BitmapShader sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float sc = Math.max(w / b.getWidth(), h / b.getHeight());
            local.setScale(sc, sc);
            local.postTranslate((w - b.getWidth() * sc) / 2f, (h - b.getHeight() * sc) / 2f);
            sh.setLocalMatrix(local);
            if (w == bw) { faceShaders.put(b, sh); faceSizes.put(b, new float[]{w, h}); }
            return sh;
        }

        /** 盒子正面：封面铺满；精致档加影碟盒塑料感（左侧铰链条、斜向覆膜反光、细边）。 */
        private void face(Canvas canvas, Series s, Bitmap b, float dim, boolean glossy) {
            float w = bw, h = bh, r = Ui.dp(ctx, 3);
            rect.set(0, 0, w, h);
            fill.setStyle(Paint.Style.FILL);
            fill.setShader(null);
            fill.setColor(CASE);
            canvas.drawRoundRect(rect, r, r, fill);
            if (b != null) {
                paint.setShader(shaderFor(b, w, h));
                canvas.drawRoundRect(rect, r, r, paint);
                paint.setShader(null);
            } else {
                text.setTextSize(Ui.dp(ctx, 15));
                String t = s.title == null ? "" : s.title;
                if (t.length() > 8) t = t.substring(0, 8) + "…";
                canvas.drawText(t, w / 2f, h / 2f, text);
            }
            if (glossy) {
                float hw = w * 0.075f;
                fill.setShader(new LinearGradient(0, 0, hw, 0, new int[]{0x73000000, 0x1AFFFFFF, 0x1F000000, 0}, new float[]{0, .33f, .66f, 1}, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, hw, h, fill);
                fill.setShader(new LinearGradient(0, 0, w, h, new int[]{0x33FFFFFF, 0x0AFFFFFF, 0, 0x1F000000}, new float[]{0, .35f, .5f, 1}, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(rect, r, r, fill);
                fill.setShader(null);
            }
            if (dim > 0) { fill.setColor(Math.round(255 * dim) << 24); canvas.drawRoundRect(rect, r, r, fill); }
            if (glossy) {
                fill.setStyle(Paint.Style.STROKE); fill.setStrokeWidth(Ui.dp(ctx, 1)); fill.setColor(0x24FFFFFF);
                canvas.drawRoundRect(rect, r, r, fill);
                fill.setStyle(Paint.Style.FILL);
            }
        }

        /** 书脊：竖在靠外那条边上往后伸一个厚度；封面压暗当底色，竖排剧名。 */
        private void spine(Canvas canvas, float d, Series s, Bitmap b) {
            float t = Math.max(Ui.dp(ctx, 5), gw * DEPTH);
            float outer = angleOf(d) > 0 ? -1f : 1f;
            float ex = outer * bw / 2;
            float z0 = outer > 0 ? 0 : -t, z1 = outer > 0 ? -t : 0;
            project(d, ex, gh / 2 - bh, z0, dst, 0);
            project(d, ex, gh / 2 - bh, z1, dst, 2);
            project(d, ex, gh / 2, z1, dst, 4);
            project(d, ex, gh / 2, z0, dst, 6);
            toQuad(t, bh);
            float facing = (float) Math.abs(Math.sin(Math.toRadians(angleOf(d))));
            canvas.save();
            canvas.concat(quad);
            canvas.clipRect(0, 0, t, bh);
            fill.setColor(CASE);
            canvas.drawRect(0, 0, t, bh, fill);
            if (b != null) { paint.setShader(shaderFor(b, t, bh)); canvas.drawRect(0, 0, t, bh, paint); paint.setShader(null); }
            fill.setColor(0x73000000);
            canvas.drawRect(0, 0, t, bh, fill);
            String title = s.title == null ? "" : s.title;
            spineText.setTextSize(Math.max(Ui.dp(ctx, 6), t * 0.5f));
            canvas.save();
            canvas.rotate(90, t / 2, bh / 2);
            Paint.FontMetrics fm = spineText.getFontMetrics();
            canvas.drawText(title, t / 2, bh / 2 - (fm.ascent + fm.descent) / 2, spineText);
            canvas.restore();
            float line = Ui.dp(ctx, 1) * 0.8f;
            fill.setColor(0x40FFFFFF); canvas.drawRect(0, 0, line, bh, fill);
            fill.setColor(0x66000000); canvas.drawRect(t - line, 0, t, bh, fill);
            fill.setColor(Math.round(255 * 0.32f * (1 - facing)) << 24); canvas.drawRect(0, 0, t, bh, fill);
            canvas.restore();
        }
        private final Paint spineText = new Paint(Paint.ANTI_ALIAS_FLAG);
        {
            spineText.setColor(0xE6FFFFFF);
            spineText.setTextAlign(Paint.Align.CENTER);
            spineText.setFakeBoldText(true);
        }

        private int slowFrames, timedFrames, fpsFrames;
        private long fpsStart, fpsLast, fpsWorst;
        @Override protected void onDraw(Canvas canvas) {
            if (items.isEmpty() || getWidth() == 0) return;
            long t0 = android.os.SystemClock.uptimeMillis();
            drawShelf(canvas);
            // 自动档：翻盒时连续掉帧（一帧画超过 24ms）就降到省电档，本次运行不再回精致
            if (anim != null && anim.isRunning()) {
                if (fpsStart == 0) { fpsStart = t0; fpsFrames = 0; fpsWorst = 0; }
                else fpsWorst = Math.max(fpsWorst, t0 - fpsLast);
                fpsFrames++; fpsLast = t0;
            } else if (fpsStart != 0) {
                android.util.Log.i("ShelfFps", (richMode ? "rich" : "lite") + " frames=" + fpsFrames + " in " + (fpsLast - fpsStart) + "ms worstGap=" + fpsWorst + "ms draw=" + (android.os.SystemClock.uptimeMillis() - t0) + "ms");
                fpsStart = 0;
            }
            if (anim == null || !anim.isRunning()) lastFrameAt = 0;
            if (richMode && Q_AUTO.equals(App.prefs().getString(PREF_QUALITY, Q_AUTO)) && anim != null && anim.isRunning()) {
                timedFrames++;
                // 量两帧间隔而不只量自己画的耗时：卡顿常来自盒面视频解码抢 CPU
                long gap = lastFrameAt == 0 ? 0 : t0 - lastFrameAt;
                if (android.os.SystemClock.uptimeMillis() - t0 > 24 || gap > 40) slowFrames++;
                lastFrameAt = t0;
                if (timedFrames >= 30 && slowFrames * 3 >= timedFrames) {
                    android.util.Log.i("ShelfPage", "auto downgrade slow=" + slowFrames + "/" + timedFrames);
                    measuredSlow = true; richMode = false; video.setRotationY(0f); invalidate();
                }
            }
        }
        private long lastFrameAt;
        private final List<Integer> order = new ArrayList<>();
        private void drawShelf(Canvas canvas) {
            gh = boxH(); gw = gh * 0.75f;
            gcx = getWidth() / 2f; gcy = Ui.dp(ctx, 34) + gh / 2f;
            int reach = Math.max(2, (int) Math.ceil((getWidth() / 2f / gw - FIRST) / STEP) + 2);
            int c = Math.round(position);
            int lo = Math.max(0, c - reach), hi = Math.min(items.size() - 1, c + reach);
            // 远的先画，近的压上面
            List<Integer> order = this.order; order.clear();
            for (int i = lo; i <= hi; i++) order.add(i);
            java.util.Collections.sort(order, (a, b) -> Float.compare(Math.abs(b - position), Math.abs(a - position)));
            float axis = gcy + gh / 2 + Ui.dp(ctx, 1);
            // 倒影：同样的变形以盒底为轴翻下来，越往下越淡。全部倒影进同一个图层、最后统一压一次渐变
            //（原来每盒开一个离屏图层，低配电视一帧十来个，翻盒就卡）
            boolean refl = richMode;   // 省电档不画倒影：低配电视上倒影图层是翻盒掉帧的大头
            int save = refl ? canvas.saveLayer(0, axis - 2, getWidth(), axis + gh * REFL + 2, null) : canvas.save();
            canvas.clipRect(0, axis, getWidth(), axis + gh * REFL + 2);
            for (int i : order) {
                if (!refl) break;
                float d = i - position;
                Series s = items.get(i);
                Bitmap b = cover(s);
                if (b == null) continue;
                use(i); coverQuad(d, true, axis);
                canvas.save(); canvas.concat(quad); face(canvas, s, b, dimOf(d), false); canvas.restore();
            }
            if (fadeAxis != axis || fadeH != gh) {
                fadeAxis = axis; fadeH = gh;
                fade.setShader(new LinearGradient(0, axis, 0, axis + gh * REFL, new int[]{0x80000000, 0x38000000, 0x0F000000, 0}, new float[]{0, .4f, .733f, 1}, Shader.TileMode.CLAMP));
            }
            if (refl) canvas.drawRect(0, axis - 2, getWidth(), axis + gh * REFL + 2, fade);
            canvas.restoreToCount(save);
            for (int i : order) {
                float d = i - position;
                Series s = items.get(i);
                Bitmap b = cover(s);
                float dim = dimOf(d);
                use(i); coverQuad(d, false, 0);
                canvas.save(); canvas.concat(quad); face(canvas, s, b, dim, richMode); canvas.restore();
                if (richMode && Math.abs(Math.sin(Math.toRadians(angleOf(d)))) > 0.035f) spine(canvas, d, s, b);
            }
        }
        private final Paint fade = new Paint();
        private float fadeAxis = -1, fadeH = -1;
        { fade.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_IN)); }

        private int Color(int g) { return 0xFF000000 | (g << 16) | (g << 8) | g; }
    }
}
