package ink.pengfei.lvguo.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import ink.pengfei.lvguo.R;
import ink.pengfei.lvguo.ui.page.DetailPage;
import ink.pengfei.lvguo.ui.page.FilterPage;
import ink.pengfei.lvguo.ui.page.HomePage;
import ink.pengfei.lvguo.ui.page.MePage;
import ink.pengfei.lvguo.ui.page.SettingsPage;
import ink.pengfei.lvguo.ui.page.SearchPage;

import java.util.ArrayList;
import java.util.List;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 唯一的主 Activity。左侧竖排导航 + 右侧页面，详情页以全屏覆盖层的形式压栈。
 *
 * 导航采用「焦点即切换」：焦点落到哪个导航项就切到哪个页面，不需要按确认键。
 * 这是电视上最省操作的做法 —— 从内容区按左回到导航只需一次按键。
 */
public class RootActivity extends ink.pengfei.lvguo.PlaybackHostActivity {

    // 导航：首页 / 榜单 / 分类 / 搜索 / 我的 / 设置（历史与收藏并入「我的」）
    public static final int TAB_HOME = 0;
    public static final int TAB_RANK = 1;
    public static final int TAB_FILTER = 2;
    public static final int TAB_SEARCH = 3;
    public static final int TAB_FAVORITES = 4;
    public static final int TAB_HISTORY = TAB_FAVORITES;
    public static final int TAB_ME = TAB_FAVORITES;
    public static final int TAB_MINE = 5;
    /** 直接打开刷剧播放器的导航动作，不对应 mPages 页面。 */
    public static final int TAB_FEED = 6;

    // 「设置」不在左侧导航里了：从「我的」进入，是一个单独的页面（仍是 TAB_MINE，返回回到「我的」）
    // 左侧导航：首页 / 刷剧 / 榜单 / 分类 / 我的 / 设置；搜索和手机遥控是首页右上角的按钮
    private static final String[] NAV_TITLES = {"推荐", "首页", "发现", "榜单", "我的", "设置"};
    private static final int[] NAV_TABS = {TAB_FEED, TAB_HOME, TAB_FILTER, TAB_RANK, TAB_ME, TAB_MINE};
    private static final int[] NAV_ICONS = {
            IconView.PLAY, IconView.HOME, IconView.DISCOVER, IconView.RANK, IconView.USER, IconView.SETTING};

    private FrameLayout mRoot;
    private ink.pengfei.lvguo.ui.widget.CoverBackdrop mCoverBackdrop;
    private FrameLayout mContent;
    private FrameLayout mOverlay;
    private LinearLayout mRail;

    private final List<NavItem> mNavItems = new ArrayList<>();
    private final Page[] mPages = new Page[TAB_FEED + 1];
    private final Map<HorizontalScrollView, WeakReference<View>> mHorizontalFocus = new WeakHashMap<>();
    private final Map<Page, WeakReference<View>> mPageFocus = new WeakHashMap<>();
    private int mCur = -1;
    private boolean mResumed;

    private DetailPage mDetail;
    private View mFocusBeforeOverlay;
    private Runnable mRestoreOverlayPosition;
    private android.app.Dialog mExitDialog;
    private boolean startupFrameDrawn;
    private boolean loginPromptChecked;

    // ------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle b) {
        sCurrent = new java.lang.ref.WeakReference<>(this);
        super.onCreate(b);
        if(ink.pengfei.lvguo.care.RestMode.enforce(this)){StartupGate.drawn();return;}   // 强制休息时段内：不进入正常界面
        try{ink.pengfei.lvguo.update.UpdateManager.cleanup(this);}catch(Throwable ignored){}
        Ui.applyTheme(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        applyImmersive();
        ink.pengfei.lvguo.net.Session.listen(sessionWatcher);
        if(ink.pengfei.lvguo.App.prefs().getBoolean("usage_consent",false))enterApplication();
        else ink.pengfei.lvguo.ui.widget.UsageConsent.show(this,this::enterApplication);
    }

    // 会话变化（退出登录 / 续期失败）：原地刷新当前页，不强制踢回登录页
    private final Runnable sessionWatcher=()->runOnUiThread(()->{
        if(isFinishing() || isDestroyed())return;
        if(mCur>=0 && mCur<mPages.length && mPages[mCur]!=null)mPages[mCur].onShow();
        if(!ink.pengfei.lvguo.net.Session.loggedIn() && ink.pengfei.lvguo.net.Session.wasExpired()){
            toast("登录已过期，当前以游客模式继续观看");
        }
    });

    private void enterApplication(){
        if(isFinishing() || isDestroyed() || mRoot!=null)return;
        ink.pengfei.lvguo.net.LibrarySync.preloadHistory();
        buildShell();
        ink.pengfei.lvguo.net.Browse.preloadFilters();
        // 电视在屏保 / 待机时拉起会被系统当成后台启动，startService 抛异常会让整个首页崩掉：失败就等回到前台再起
        try{startService(new Intent(this,ink.pengfei.lvguo.remote.LocalService.class));}catch(IllegalStateException e){android.util.Log.w("GuoDuo","LocalService deferred: "+e.getMessage());}
        switchTab(TAB_HOME,true);
        focusNav(TAB_HOME);
        // 导航默认收起：启动后把焦点交给内容区（首页数据到达后会再落到第一张卡）。
        mPages[TAB_HOME].focusFirst();
        reportStartupDrawn();
        // 果多：启动不弹「继续观看」——首页第一行就是继续观看
        maybeShowLoginPrompt();
        String switched=ink.pengfei.lvguo.net.Accounts.takeSwitchedName();
        if(!switched.isEmpty())toast("已切换到「"+switched+"」");
        else if(ink.pengfei.lvguo.net.Accounts.askOnStart())mRoot.post(()->{if(!isFinishing())ink.pengfei.lvguo.ui.widget.AccountActions.maybeAskOnStart(this);});
    }

    private void maybeShowLoginPrompt(){
        if(loginPromptChecked || mRoot==null || isFinishing() || isDestroyed())return;
        if(ink.pengfei.lvguo.net.Session.loggedIn() || ink.pengfei.lvguo.care.RestMode.isResting())return;
        if(!ink.pengfei.lvguo.App.prefs().getBoolean("usage_consent",false))return;
        loginPromptChecked=true;
        mRoot.post(()->{
            if(mResumed && !isFinishing() && !ink.pengfei.lvguo.net.Session.loggedIn() && !ink.pengfei.lvguo.care.RestMode.isResting()){
                ink.pengfei.lvguo.ui.widget.LoginPrompt.showIfFirstVisit(this,()->{
                    if(mCur==TAB_HOME && mPages[TAB_HOME]!=null)mPages[TAB_HOME].focusFirst();
                });
            }
        });
    }

    /** 首页首帧真正上屏时通知启动页；之前已出过画（进程还活着）时 onResume 直接放行。 */
    private void reportStartupDrawn(){
        final View decor=getWindow().getDecorView();
        decor.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener(){
            @Override public boolean onPreDraw(){
                android.view.ViewTreeObserver observer=decor.getViewTreeObserver();
                if(observer.isAlive())observer.removeOnPreDrawListener(this);
                startupFrameDrawn=true;
                StartupGate.drawn();
                return true;
            }
        });
    }

    /** 停在首页等界面（没在看剧）时，到了休息开始时间直接进入休息页，不需要倒计时。 */
    private final android.os.Handler mainHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable restWatch=new Runnable(){public void run(){
        mainHandler.removeCallbacks(this);
        if(isFinishing())return;
        if(ink.pengfei.lvguo.care.RestMode.enforce(RootActivity.this))return;
        mainHandler.postDelayed(this,15_000L);
    }};

    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);if(hasFocus)applyImmersive();
        if(hasFocus)checkReservations();   // 回到首页、或别的弹窗刚关掉
    }

    /** 预约的剧上线提醒；正在刷推荐、开着详情或有别的弹窗时先不打扰。 */
    private void checkReservations(){
        if(mRoot==null || ink.pengfei.lvguo.care.RestMode.isResting())return;
        ink.pengfei.lvguo.ui.widget.ReservationAlert.check(this,()->mResumed && hasWindowFocus() && mCur!=TAB_FEED && !isOverlayOpen() && !ink.pengfei.lvguo.care.RestMode.isResting());
    }

    /** 离开首页时最近看的那部和集数：回来变了才刷新书架 / 继续观看，没登录时没有云端同步来触发 */
    private String mLastWatched;
    private static String lastWatched(){
        java.util.List<ink.pengfei.lvguo.store.Store.Item> h=ink.pengfei.lvguo.store.Store.history();
        return h.isEmpty()?"":h.get(0).seriesId+"#"+h.get(0).episodeIndex;
    }

    @Override protected void onResume(){
        super.onResume();
        Ui.enforceLandscape(this);
        mResumed=true;
        if(ink.pengfei.lvguo.care.RestMode.enforce(this))return;
        if(startupFrameDrawn)StartupGate.drawn();
        try{startService(new Intent(this,ink.pengfei.lvguo.remote.LocalService.class));}catch(IllegalStateException ignored){}
        restWatch.run();
        maybeShowLoginPrompt();
        // 播放器会把全局调色板强制成深色；返回后恢复 App 选定的主题，后续新建的视图才一致。
        Ui.applyTheme(this);
        for (NavItem it : mNavItems) paintNav(it, it.index == navIndex(mCur));
        if(mLastWatched!=null && !mLastWatched.equals(lastWatched()))ink.pengfei.lvguo.store.Store.notifyChanged();
        mLastWatched=null;
        // 在后台期间登录失效了：直接回扫码页；否则距上次续期太久就补一次续期
        if(ink.pengfei.lvguo.net.Session.loggedIn()){
            ink.pengfei.lvguo.net.LibrarySync.keepAliveIfStale();
            ink.pengfei.lvguo.net.LibrarySync.pull();
        }
        // 检查更新：打开首页同时检查安装包升级与单文件 Core 热更新（均在后台执行，不阻塞首帧）
        try{getWindow().getDecorView().post(()->{
            try{
                if(!isFinishing()&&!ink.pengfei.lvguo.care.RestMode.isResting()){
                    ink.pengfei.lvguo.update.UpdateManager.onHomeResume(this);
                    ink.pengfei.lvguo.core.CoreUpdateManager.onHomeResume(this);
                }
            }catch(Throwable ignored){}
        });}catch(Throwable ignored){}
    }

    private void applyImmersive() {
        View decor = getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        // 浅色主题下，万一系统栏露出来，用深色图标。
        if (!Ui.isDark) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    private void buildShell() {
        mRoot = new FrameLayout(this);
        mRoot.setBackgroundColor(Ui.BG);
        mCoverBackdrop=new ink.pengfei.lvguo.ui.widget.CoverBackdrop(this);mRoot.addView(mCoverBackdrop,new FrameLayout.LayoutParams(-1,-1));

        mContent = new FrameLayout(this);
        mContent.setId(View.generateViewId());
        mContent.setClipChildren(false);

        FrameLayout.LayoutParams contentLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        contentLp.leftMargin = 0;   // 果多：左侧导航去掉，页面铺满；导航在顶部（mTopNav）
        contentLp.topMargin = Ui.dp(this, TOP_NAV_DP);
        mRoot.addView(mContent, contentLp);

        // 导航展开时压在内容上的左侧渐变，保证文字可读；收起时完全透明。
        mRailScrim = new View(this);
        mRailScrim.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Ui.alpha(Ui.BG, 0xFA), Ui.alpha(Ui.BG, 0xE6), Ui.alpha(Ui.BG, 0x80), Ui.alpha(Ui.BG, 0x00)}));
        mRailScrim.setAlpha(0f);
        mRoot.addView(mRailScrim, new FrameLayout.LayoutParams(Ui.dp(this, 620), ViewGroup.LayoutParams.MATCH_PARENT));

        mRail = buildRail();
        mRail.setVisibility(View.GONE);
        mRail.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mRoot.addView(mRail, new FrameLayout.LayoutParams(Ui.dp(this, Ui.RAIL_W), ViewGroup.LayoutParams.MATCH_PARENT));
        mRoot.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> {
            setRailOpen(isDescendant(mRail, newFocus));
            rememberHorizontalFocus(newFocus);
            rememberPageFocus(newFocus);
        });

        mOverlay = new FrameLayout(this);
        mOverlay.setVisibility(View.GONE);
        mOverlay.setBackgroundColor(Ui.BG);
        mRoot.addView(mOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildTopNav();
        setContentView(mRoot);
    }

    /**
     * 切换主题：不 recreate 整个 Activity（会黑屏闪一下、焦点全丢），
     * 而是淡出 → 用新调色板原地重建界面 → 回到设置页并把焦点放回原来那一行 → 淡入。
     */
    public void applyThemeInPlace(String focusKey){
        if(mRoot==null){recreate();return;}
        final View old=mRoot;
        old.animate().alpha(0f).setDuration(140).withEndAction(()->{
            Ui.applyTheme(this);
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
            applyImmersive();
            for(int i=0;i<mPages.length;i++)mPages[i]=null;
            mNavItems.clear();mDetail=null;mCur=-1;
            buildShell();
            mRoot.setAlpha(0f);
            // 换主题 / 画面效果后回到原处：我的 → 设置页，焦点回到刚改的那一项
            switchTab(TAB_MINE,true);
            mSettings=(ink.pengfei.lvguo.ui.page.SettingsPage)mPages[TAB_MINE];
            if(mSettings!=null)mSettings.restoreFocus(focusKey);
            mRoot.animate().alpha(1f).setDuration(200).start();
        }).start();
    }

    // ------------------------------------------------------------ 左侧导航

    private final class NavItem {
        FrameLayout box;
        View bar;
        IconView icon;
        TextView label;
        int index;
    }

    private View mRailScrim;
    private static java.lang.ref.WeakReference<RootActivity> sCurrent = new java.lang.ref.WeakReference<>(null);
    /** 当前打开的主界面（手机改电视设置时用来原地生效），可能为空。 */
    public static RootActivity current() { return sCurrent.get(); }
    private TextView mRailWordmark;
    private View mLogoRow;
    private boolean mRailOpen;
    private android.animation.ValueAnimator mRailAnim;

    /** 收起：只露图标；展开：图标 + 文字，宽度动画到 RAIL_OPEN_W 并压上左侧渐变。 */
    private void setRailOpen(boolean open) {
        // 导航只显示图标，不再展开文字。
        if (true) return;
        if (mRail == null || open == mRailOpen) return;
        mRailOpen = open;
        if (mRailAnim != null) mRailAnim.cancel();
        final ViewGroup.LayoutParams lp = mRail.getLayoutParams();
        mRailAnim = android.animation.ValueAnimator.ofInt(lp.width, Ui.dp(this, open ? Ui.RAIL_OPEN_W : Ui.RAIL_W));
        mRailAnim.setDuration(open ? 220 : 180);
        mRailAnim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f));
        mRailAnim.addUpdateListener(a -> { lp.width = (int) a.getAnimatedValue(); mRail.setLayoutParams(lp); });
        mRailAnim.start();
        mRailScrim.animate().cancel();
        mRailScrim.animate().alpha(open ? 1f : 0f).setDuration(open ? 220 : 160).start();
        float labelAlpha = open ? 1f : 0f;
        mRailWordmark.animate().alpha(labelAlpha).setDuration(160).start();
        for (NavItem it : mNavItems) it.label.animate().alpha(labelAlpha).setDuration(open ? 200 : 100).start();
    }

    private LinearLayout buildRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setClipChildren(false);
        rail.setPadding(0, Ui.dp(this, 22), 0, Ui.dp(this, 16));   // 6 项 × 70dp + logo 刚好放进 540dp 高度
        // 导航与内容区分开：导航用卡片色底（浅色=白、深色=比背景亮一级），内容区是页面底色
        rail.setBackground(Ui.glass(this, 0));   // 果多：玻璃导航（半透明冷炭 + 1px 高光描边）

        // Logo：果子标 + 下方「绿果TV」字标（TV 用主题色），和菜单文字一起显示 / 隐藏
        LinearLayout logoRow = Ui.column(this);
        logoRow.setGravity(Gravity.CENTER_HORIZONTAL);
        android.widget.ImageView mark = new android.widget.ImageView(this);
        mark.setImageResource(ink.pengfei.lvguo.R.drawable.logo_mark);
        mark.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        logoRow.addView(mark, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        android.text.SpannableString word = new android.text.SpannableString("果多");
        mRailWordmark = Ui.text(this, "", 13, Ui.TEXT, true);
        mRailWordmark.setText(word);
        mRailWordmark.setSingleLine(true);
        mRailWordmark.setVisibility(railLabels() ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams llp = Ui.lp(-2, -2);
        llp.topMargin = Ui.dp(this, 3);
        logoRow.addView(mRailWordmark, llp);
        LinearLayout.LayoutParams logoLp = Ui.lp(Ui.dp(this, Ui.RAIL_W), -2);
        logoLp.bottomMargin = Ui.dp(this, railLabels() ? 8 : 20);
        mLogoRow = logoRow;
        rail.addView(logoRow, logoLp);

        LinearLayout menuItems = new LinearLayout(this);
        menuItems.setOrientation(LinearLayout.VERTICAL);
        menuItems.setClipChildren(false);
        menuItems.setClipToPadding(false);
        Ui.padding(menuItems, 0, 4, 0, 4);
        // 菜单超出屏幕高度时可以滚动（焦点移到哪里就滚到哪里）
        ScrollView menuScroll = new ink.pengfei.lvguo.ui.widget.FocusScrollView(this);
        menuScroll.setVerticalScrollBarEnabled(false);
        menuScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        menuScroll.setClipChildren(false);
        menuScroll.setFillViewport(true);
        menuScroll.addView(menuItems, new ScrollView.LayoutParams(-1, -2));
        rail.addView(menuScroll, Ui.lp(-1, 0, 1f));

        for (int i = 0; i < NAV_TITLES.length; i++) {
            final int idx = NAV_TABS[i];
            final NavItem it = new NavItem();
            it.index = idx;

            FrameLayout box = new FrameLayout(this);
            box.setFocusable(true);
            box.setFocusableInTouchMode(true);
            box.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            box.setId(View.generateViewId());
            box.setContentDescription(NAV_TITLES[i]);
            if (Build.VERSION.SDK_INT >= 26) box.setDefaultFocusHighlightEnabled(false);

            // 当前页指示：左缘的短竖条
            View bar = new View(this);
            // 当前页：图标下方的品牌色小圆点
            bar.setBackground(Ui.pill(this, Ui.PRIMARY));
            bar.setVisibility(View.GONE);
            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    Ui.dp(this, 5), Ui.dp(this, 5), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            barLp.bottomMargin = Ui.dp(this, 6);
            box.addView(bar, barLp);

            IconView icon = new IconView(this, NAV_ICONS[i], railLabels() ? 26 : 28);
            TextView label = navLabel(NAV_TITLES[i]);
            box.addView(navContent(icon, label), new FrameLayout.LayoutParams(-1, -1));

            box.setOnFocusChangeListener((v, has) -> {
                if (has && intentionalRailFocus) switchTab(idx, false);
                paintNav(it, it.index == navIndex(mCur));
            });
            box.setOnTouchListener((v,event)->{
                if(event.getActionMasked()==android.view.MotionEvent.ACTION_UP){focusNav(idx);v.performClick();}
                return true;
            });
            box.setOnClickListener(v -> {
                for (int guard = 0; guard < 64 && isOverlayOpen(); guard++) closeOverlay();
                switchTab(idx, false);
                if (idx == TAB_FEED) focusFeed();
            });

            // 56dp 圆角方块居中在导航栏里（图标中心距屏幕左缘 54dp，在电视安全区内）
            // 六个入口要在常见电视上一屏放下；导航顺序与焦点移动保持一致。
            menuItems.addView(box, lp2());

            it.box = box;
            it.bar = bar;
            it.icon = icon;
            it.label = label;
            mNavItems.add(it);
        }
        return rail;
    }

    /** 导航文字（图标下方两个字），可在 设置 → 外观 关掉。 */
    public static boolean railLabels() { return ink.pengfei.lvguo.App.prefs().getBoolean("rail_labels", true); }

    private LinearLayout.LayoutParams lp2() {
        boolean labels = railLabels();
        // 六个入口在常见 540dp 高的电视上一屏放下，焦点移动不需要滚动导航。
        int w = labels ? 72 : 60, h = labels ? 64 : 60;
        LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(this, w), Ui.dp(this, h));
        lp.leftMargin = Ui.dp(this, (Ui.RAIL_W - w) / 2);
        lp.bottomMargin = Ui.dp(this, labels ? 6 : 8);
        return lp;
    }

    private TextView navLabel(String text) {
        TextView label = Ui.text(this, text, 12, Ui.TEXT_2, false);
        label.setSingleLine(true);
        label.setGravity(Gravity.CENTER);
        return label;
    }

    private LinearLayout navContent(IconView icon, TextView label) {
        LinearLayout col = Ui.column(this);
        col.setGravity(Gravity.CENTER);
        col.addView(icon);
        LinearLayout.LayoutParams lbp = Ui.lp(-2, -2); lbp.topMargin = Ui.dp(this, 3);
        col.addView(label, lbp);
        label.setVisibility(railLabels() ? View.VISIBLE : View.GONE);
        return col;
    }

    /** 设置里切换「导航栏文字」后原地生效，不重建界面。 */
    public void applyRailLabels() {
        boolean labels = railLabels();
        List<NavItem> all = new ArrayList<>(mNavItems);
        if (mRailWordmark != null) mRailWordmark.setVisibility(labels ? View.VISIBLE : View.GONE);
        if (mLogoRow != null) { ((LinearLayout.LayoutParams) mLogoRow.getLayoutParams()).bottomMargin = Ui.dp(this, labels ? 8 : 20); mLogoRow.requestLayout(); }
        for (NavItem it : all) {
            it.label.setVisibility(labels ? View.VISIBLE : View.GONE);
            it.icon.getLayoutParams().width = it.icon.getLayoutParams().height = Ui.dp(this, labels ? 26 : 28);
            it.icon.requestLayout();
            it.box.setLayoutParams(lp2());
            paintNav(it, it.index == mCur);
        }
    }


    private void paintNav(NavItem it, boolean active) {
        boolean focused = it.box.hasFocus();
        it.box.setBackground(focused ? Ui.round(this, Ui.FOCUS_FILL, 18) : null);
        Ui.focus(it.box);
        // 有文字时靠文字/图标的主题色表示当前页，不再画底部小圆点（会和文字挤在一起）
        it.bar.setVisibility(active && !focused && !railLabels() ? View.VISIBLE : View.GONE);
        int color = focused ? Ui.ON_FOCUS : active ? Ui.ACCENT_TEXT : Ui.TEXT_3;
        it.icon.setColor(color);
        it.label.setTextColor(color);   // 文字与图标同色：选中/当前页时一起变色
        it.label.setTypeface(android.graphics.Typeface.defaultFromStyle(focused || active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
    }

    // ------------------------------------------------------------ 页面切换

    public void switchTab(int index, boolean force) {
        ink.pengfei.lvguo.media.PlaybackWarmup.cancel();
        if (index < 0 || index >= mPages.length) return;
        if (index == mCur && !force) return;
        boolean leavingFeed=mCur==TAB_FEED;
        if (mCur >= 0 && mPages[mCur] != null) mPages[mCur].onHide();
        mCur = index;
        if (mCoverBackdrop != null) mCoverBackdrop.setHero(index == TAB_HOME);

        // 搜索页从首页右上角进入：导航上点亮「首页」
        for (NavItem it : mNavItems) paintNav(it, it.index == navIndex(index));

        if (mPages[index] == null) {
            mPages[index] = createPage(index);
            mPages[index].attach(this);
            mContent.addView(mPages[index].root, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        for (int i = 0; i < mPages.length; i++) {
            if (mPages[i] != null) {
                mPages[i].root.setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
        }
        Page p = mPages[index];
        setTopNavShown(index != TAB_FEED && !shelfHome(index));
        paintTopNav();
        if (!force && index != TAB_FEED && !leavingFeed) Ui.enter(p.root, 0, 14, 220);   // 切换页面：轻微上浮淡入
        p.onShow();
        NavItem nav = navItem(index);
        if (nav != null) p.bindNav(nav.box.getId());
    }

    private Page createPage(int index) {
        switch (index) {
            case TAB_FEED:
                return new ink.pengfei.lvguo.ui.page.FeedPage();
            case TAB_RANK:
                return new FilterPage(true);
            case TAB_FILTER:
                return new FilterPage(false);
            case TAB_SEARCH:
                return new SearchPage();
            case TAB_ME:
                return new MePage();
            case TAB_MINE:
                return new SettingsPage();
            default:
                return ink.pengfei.lvguo.ui.page.ShelfPage.enabled() ? new ink.pengfei.lvguo.ui.page.ShelfPage() : new HomePage();
        }
    }

    private static boolean isDescendant(View parent, View child) {
        if (parent == null || child == null) return false;
        View cur = child;
        while (cur != null) {
            if (cur == parent) return true;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return false;
    }

    private static HorizontalScrollView horizontalAncestor(View view) {
        View current = view;
        while (current != null) {
            if (current instanceof HorizontalScrollView) return (HorizontalScrollView) current;
            current = current.getParent() instanceof View ? (View) current.getParent() : null;
        }
        return null;
    }

    private void rememberHorizontalFocus(View focused) {
        HorizontalScrollView row = horizontalAncestor(focused);
        if (row != null && focused != row) mHorizontalFocus.put(row, new WeakReference<>(focused));
    }

    private void rememberPageFocus(View focused) {
        if (focused == null || mCur < 0 || mCur >= mPages.length) return;
        Page page = mPages[mCur];
        if (page != null && isDescendant(page.root, focused))
            mPageFocus.put(page, new WeakReference<>(focused));
    }

    /** Return to the current page's last focused control when leaving the rail. */
    private void focusPageRemembered() {
        Page page = mCur >= 0 && mCur < mPages.length ? mPages[mCur] : null;
        if (page == null) return;
        if (mCur == TAB_FEED) { page.focusFirst(); return; }
        WeakReference<View> reference = mPageFocus.get(page);
        View remembered = reference == null ? null : reference.get();
        if (remembered != null && remembered.isAttachedToWindow()
                && isDescendant(page.root, remembered)
                && remembered.getVisibility() == View.VISIBLE && remembered.isFocusable()
                && remembered.requestFocus(View.FOCUS_RIGHT)) return;
        page.focusFirst();
    }

    private View rememberedHorizontalFocus(HorizontalScrollView row) {
        if (row instanceof ink.pengfei.lvguo.ui.widget.HScrollRow) {
            View remembered = ((ink.pengfei.lvguo.ui.widget.HScrollRow) row).rememberedFocus();
            if (remembered != null) return remembered;
        }
        WeakReference<View> reference = mHorizontalFocus.get(row);
        View remembered = reference == null ? null : reference.get();
        return remembered != null && remembered.isAttachedToWindow() && isDescendant(row, remembered)
                && remembered.getVisibility() == View.VISIBLE && remembered.isFocusable() ? remembered : null;
    }

    /** 手机扫码输入：切到搜索页，把手机上的文字同步到搜索框（submit = 执行搜索）。 */
    public void remoteSearchInput(String text, boolean submit) {
        ink.pengfei.lvguo.remote.Pairing.dismiss();
        if (mCur != TAB_SEARCH) { for (int guard = 0; guard < 64 && isOverlayOpen(); guard++) closeOverlay(); switchTab(TAB_SEARCH, false); }
        Page p = mPages[TAB_SEARCH];
        if (p instanceof ink.pengfei.lvguo.ui.page.SearchPage) ((ink.pengfei.lvguo.ui.page.SearchPage) p).remoteInput(text, submit);
    }

    public Page page(int index) {
        return mPages[index];
    }

    // ------------------------------------------------------------ 详情覆盖层

    // 「查看全部」页：放在覆盖层里；从它打开详情时把它记下来，关闭详情时回到它（焦点回到原卡片）
    private ink.pengfei.lvguo.ui.Page mListPage;
    private View mFocusInList;
    private boolean mDetailOverList;
    /** 覆盖层里的页面栈（设置 → 关于 …），返回逐层回退。 */
    private final List<Object[]> mPageStack = new ArrayList<>();

    /** 在覆盖层里打开一个全屏子页面（查看全部 / 关于…），返回键回到原处。 */
    public void openList(ink.pengfei.lvguo.ui.Page page) {
        if(!isOverlayOpen()){
            mFocusBeforeOverlay = currentFocus();
            if(mPages[mCur]!=null)mRestoreOverlayPosition=mPages[mCur].rememberScroll();
        }
        // 已经开着一个整页（如设置）再打开下一页（如关于）：压栈，返回时回到上一页原来的焦点
        if (isOverlayOpen() && mListPage != null && mListPage.root.getParent() == mOverlay && mListPage != page) {
            mPageStack.add(new Object[]{mListPage, currentFocus()});
        } else if (isOverlayOpen() && mDetail != null && mDetail.root.getParent() == mOverlay) {
            // 从详情打开作者主页：整个详情页留在栈里（下一部剧用新的详情页），返回时原样回来
            mPageStack.add(new Object[]{mDetail, currentFocus(), mListPage, mFocusInList, mDetailOverList});
            mDetail = null; mFocusInList = null;
        }
        page.attach(this);
        mListPage = page; mDetailOverList = false;
        mOverlay.removeAllViews();
        mOverlay.addView(page.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mOverlay.setVisibility(View.VISIBLE);
        mOverlay.animate().cancel(); mOverlay.setAlpha(1f);
        Ui.enter(page.root, 40, 0, 240);   // 整页从右侧滑入
        mRail.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if (mTopNav != null) mTopNav.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mContent.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        page.onShow();
    }

    /** 作者主页。本来就是从这位作者的主页点进详情的，直接退回去，不重复叠一层。 */
    public void openAuthor(String userId, String name, String avatar) {
        if (mDetailOverList && mListPage instanceof ink.pengfei.lvguo.ui.page.AuthorPage
                && userId.equals(((ink.pengfei.lvguo.ui.page.AuthorPage) mListPage).userId())) { closeOverlay(); return; }
        openList(new ink.pengfei.lvguo.ui.page.AuthorPage(userId, name, avatar));
    }

    public void openDetail(ink.pengfei.lvguo.model.Series s) {
        if(isOverlayOpen() && mListPage!=null && mListPage.root.getParent()==mOverlay){
            mFocusInList = currentFocus(); mDetailOverList = true;
        }
        if(!isOverlayOpen()){
            mFocusBeforeOverlay = currentFocus();
            if(mPages[mCur]!=null)mRestoreOverlayPosition=mPages[mCur].rememberScroll();
        }
        if (mDetail == null) {
            mDetail = new DetailPage();
            mDetail.attach(this);
        }
        mDetail.setSeries(s);
        mOverlay.removeAllViews();
        mOverlay.addView(mDetail.root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mOverlay.setVisibility(View.VISIBLE);
        mOverlay.animate().cancel();
        mOverlay.setAlpha(1f);
        Ui.enter(mDetail.root, 40, 0, 240);   // 详情从右侧滑入
        mRail.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if (mTopNav != null) mTopNav.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mContent.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        mDetail.onEnter();
    }

    public void closeOverlay() {
        if (mOverlay.getVisibility() != View.VISIBLE) return;
        // 详情是从「查看全部」页打开的：先回到全部页，焦点放回原来那张卡片
        if (mDetailOverList && mListPage != null) {
            mDetailOverList = false;
            if (mDetail != null) mDetail.onLeave();
            mOverlay.removeAllViews();
            mOverlay.addView(mListPage.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View f = mFocusInList; mFocusInList = null;
            if (f != null && f.isAttachedToWindow()) { f.requestFocus(); } else mListPage.focusFirst();
            return;
        }
        if (!mPageStack.isEmpty()) {
            Object[] prev = mPageStack.remove(mPageStack.size() - 1);
            Page shown = (Page) prev[0];
            if (prev.length > 2) {   // 上一层是详情页
                mDetail = (DetailPage) shown; mListPage = (Page) prev[2];
                mFocusInList = (View) prev[3]; mDetailOverList = (Boolean) prev[4];
            } else mListPage = shown;
            mOverlay.removeAllViews();
            mOverlay.addView(shown.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            View f = (View) prev[1];
            if (f != null && f.isAttachedToWindow()) f.requestFocus(); else shown.focusFirst();
            return;
        }
        mListPage = null;
        mContent.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (mTopNav != null) mTopNav.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        // 先把焦点还给原来的控件，再隐藏覆盖层：反过来的话系统会先把焦点塞给第一个可聚焦控件
        // （设置页会因此切到「通用」分类、重建右栏，原来那一行就没了）
        View back = mFocusBeforeOverlay; mFocusBeforeOverlay = null;
        boolean restored = back != null && back.isAttachedToWindow() && back.requestFocus();
        mOverlay.setVisibility(View.GONE);
        mOverlay.removeAllViews();
        if (!restored) {
            Page p = mPages[mCur];
            if (p != null) p.focusFirst();
        }
        if (mDetail != null) mDetail.onLeave();
        // 从推荐的玻璃菜单「选集」进的详情：关掉后回到推荐接着播
        if (mCur == TAB_FEED && mFeedPausedForDetail) { mFeedPausedForDetail = false; showFeed(); focusFeed(); }
        if(mRestoreOverlayPosition!=null){Runnable restore=mRestoreOverlayPosition;mRestoreOverlayPosition=null;restore.run();mContent.post(restore);}
        // 恢复滚动位置后，确保焦点所在的控件仍在屏幕内（否则焦点会停在看不见的地方）
        if(restored){final View f=back;mContent.postDelayed(()->{if(f.isAttachedToWindow()&&f.hasFocus())f.requestRectangleOnScreen(new android.graphics.Rect(0,0,f.getWidth(),f.getHeight()),false);},60);}
    }

    /** 当前焦点：getCurrentFocus() 在窗口刚切换时可能为空，兜底用视图树查找。 */
    private View currentFocus() {
        View f = getCurrentFocus();
        if (f == null && getWindow() != null) f = getWindow().getDecorView().findFocus();
        return f;
    }

    private android.content.Intent mAuthorReturn;
    private Page mAuthorReturnPage;

    /** 从找剧左侧导航跳回来：切到对应页并把焦点放在导航上。 */
    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        String detail = intent.getStringExtra("open_detail");
        if (detail != null && mRoot != null) {
            if (!(isOverlayOpen() && mDetail != null && mDetail.root.getParent() == mOverlay && detail.equals(mDetail.seriesId()))) {
                ink.pengfei.lvguo.model.Series s = new ink.pengfei.lvguo.model.Series();
                s.seriesId = detail; s.title = intent.getStringExtra("open_detail_title"); s.cover = intent.getStringExtra("open_detail_cover");
                openDetail(s);
            }
            return;
        }
        String author = intent.getStringExtra("open_author");
        if (author != null && mRoot != null) {
            openAuthor(author, intent.getStringExtra("open_author_name"), intent.getStringExtra("open_author_avatar"));
            mAuthorReturn = intent.getParcelableExtra("open_author_return"); mAuthorReturnPage = mListPage;
            return;
        }
        int tab = intent.getIntExtra("open_tab", -1);
        if (tab >= 0 && mRoot != null) {
            for (int guard = 0; guard < 64 && isOverlayOpen(); guard++) closeOverlay();
            switchTab(tab, false);
            Page page = mPages[tab];
            if (page != null) mRoot.post(page::focusFirst);
        }
    }

    public boolean isOverlayOpen() {
        return mOverlay.getVisibility() == View.VISIBLE;
    }

    // ------------------------------------------------------------ 键处理

    private long backDownTime=-1;
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if(mRoot==null)return super.dispatchKeyEvent(event);
        if(event.getKeyCode()==KeyEvent.KEYCODE_BACK){
            if(event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0)backDownTime=event.getDownTime();
            if(event.getAction()==KeyEvent.ACTION_UP){
                // Some remotes assign a new downTime to KEY_UP; pair by ownership.
                boolean complete=backDownTime>=0 && !event.isCanceled();
                backDownTime=-1;
                if(complete)handleBack();
            }
            return true;
        }
        // 首页专辑架：左右翻盒、OK 播放、长按 OK 详情、下 = 分类、上 = 顶部菜单栏
        if (mCur == TAB_HOME && !isOverlayOpen() && mPages[TAB_HOME] instanceof ink.pengfei.lvguo.ui.page.ShelfPage
                && ((ink.pengfei.lvguo.ui.page.ShelfPage) mPages[TAB_HOME]).handleKey(event)) return true;
        // 首页「类别」玻璃下拉开着：上下选、确定进
        if (mCur == TAB_HOME && !isOverlayOpen() && mPages[TAB_HOME] instanceof HomePage
                && ((HomePage) mPages[TAB_HOME]).handleKey(event)) return true;
        if (mCur == TAB_FEED && !isFeedMasked() && !isOverlayOpen() && !isDescendant(mRail,currentFocus())) {
            if(playbackKey(event))return true;
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event);
        if (mCur == TAB_FEED && isFeedMasked() && !isOverlayOpen() && !isDescendant(mRail, currentFocus())) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.getRepeatCount() == 0) focusFeed();
                return true;
            }
            focusNav(TAB_FEED);
        }
        int key = event.getKeyCode();
        int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                : key == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                : key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                : key == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
        if (direction == 0) return super.dispatchKeyEvent(event);
        View focused = currentFocus();
        // 先交给当前焦点自己处理（控件的方向键逻辑，如设置分类「右键进第一项、左键回当前分类」），
        // 它不处理时再按几何位置找下一个焦点；之前直接几何查找，控件自己的逻辑全被跳过
        if (focused != null && !isDescendant(mRail, focused) && focused.dispatchKeyEvent(event)) return true;
        if (isOverlayOpen()) {
            View next = focused == null ? null : android.view.FocusFinder.getInstance()
                    .findNextFocus(mOverlay, focused, direction);
            if (next == null || !isDescendant(mOverlay, next)) return true;
            next.requestFocus(direction); return true;
        }
        if (isDescendant(mRail, focused)) {
            if (direction == View.FOCUS_RIGHT) { focusPageRemembered(); return true; }
            if (direction == View.FOCUS_LEFT) return true;
            // 按导航上的实际顺序移动（找剧不是页面，之前按页面序号跳会直接跳过它）
            List<NavItem> order = railOrder();
            int at = 0;
            for (int i = 0; i < order.size(); i++) if (isDescendant(order.get(i).box, focused) || order.get(i).box == focused) at = i;
            int to = Math.max(0, Math.min(order.size() - 1, at + (direction == View.FOCUS_DOWN ? 1 : -1)));
            NavItem target = order.get(to);
            focusNav(target.index);
            return true;
        }
        // 顶部导航：左右在导航里走，下 = 回到页面
        if (mTopNav != null && isDescendant(mTopNav, focused)) {
            if (direction == View.FOCUS_DOWN) { if (mCur == TAB_FEED) focusFeed(); else focusPageRemembered(); return true; }
            if (direction == View.FOCUS_UP) return true;
            int at = mTopNavItems.indexOf(focused);
            int to = at + (direction == View.FOCUS_RIGHT ? 1 : -1);
            if (at >= 0 && to >= 0 && to < mTopNavItems.size()) mTopNavItems.get(to).requestFocus();
            return true;
        }
        Page page = mPages[mCur];
        if (page != null && isDescendant(page.root, focused)) {
            // Page widgets often provide an explicit edge target (for example the
            // first card in each grid row points left to the rail). Respect it
            // before geometric search, which can otherwise pick a filter near
            // the top of a scrolled page and move the whole page unexpectedly.
            int explicitId = direction == View.FOCUS_LEFT ? focused.getNextFocusLeftId()
                    : direction == View.FOCUS_RIGHT ? focused.getNextFocusRightId()
                    : direction == View.FOCUS_UP ? focused.getNextFocusUpId()
                    : focused.getNextFocusDownId();
            View explicit = explicitId == View.NO_ID ? null : mRoot.findViewById(explicitId);
            // 上键指向自己 = 页面最顶上：交给顶部导航，不要原地卡住
            if (explicit == focused && direction == View.FOCUS_UP) { focusTopNav(); return true; }
            if (explicit != null && explicit.isFocusable() && explicit.getVisibility() == View.VISIBLE
                    && (isDescendant(page.root, explicit) || isDescendant(mRail, explicit))
                    && explicit.requestFocus(direction)) return true;
            ViewGroup scope = page instanceof SearchPage ? ((SearchPage) page).focusScope(focused, direction) : (ViewGroup) page.root;
            View next = android.view.FocusFinder.getInstance().findNextFocus(scope, focused, direction);
            if (next != null && isDescendant(page.root, next)) {
                if (direction == View.FOCUS_UP || direction == View.FOCUS_DOWN) {
                    HorizontalScrollView currentRow = horizontalAncestor(focused);
                    HorizontalScrollView targetRow = horizontalAncestor(next);
                    if (targetRow != null && targetRow != currentRow) {
                        View remembered = rememberedHorizontalFocus(targetRow);
                        if (remembered != null) next = remembered;
                    }
                }
                next.requestFocus(direction); return true;
            }
            // 页面最上面再按上：到顶部导航的当前页
            if (direction == View.FOCUS_UP) focusTopNav();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if(event.getRepeatCount()==0)handleBack();return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            // 菜单键：焦点跳到顶部导航（播放器里菜单键是呼出右侧玻璃菜单，由播放器自己处理）
            if (!isOverlayOpen() && mCur != TAB_FEED) focusTopNav(); else if (!isOverlayOpen()) openSettings();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public void onBackPressed(){if(mRoot==null)finish();else handleBack();}
    /** 打开设置页（从「我的」或遥控器菜单键进入），焦点落在分类上。 */
    /** 设置：和「关于」一样是单独的整页（覆盖层），返回回到打开它的地方（「我的」里的设置入口）。 */
    private ink.pengfei.lvguo.ui.page.SettingsPage mSettings;
    public void openSettings(){
        for(int guard=0;guard<64 && isOverlayOpen();guard++)closeOverlay();   // 关掉所有层再打开设置
        switchTab(TAB_MINE,false);
        mSettings=(ink.pengfei.lvguo.ui.page.SettingsPage)mPages[TAB_MINE];
        final ink.pengfei.lvguo.ui.page.SettingsPage sp=mSettings;
        mRoot.post(sp::focusFirst);
    }

    /** 首页右上角「搜索」：打开搜索页，返回回到首页的搜索按钮。 */
    public void openSearch(){
        for(int guard=0;guard<64 && isOverlayOpen();guard++)closeOverlay();
        switchTab(TAB_SEARCH,false);
        final Page sp=mPages[TAB_SEARCH];
        mRoot.post(sp::focusFirst);
    }

    private void handleBack(){
        if(ink.pengfei.lvguo.ui.widget.PosterCard.dismissActive())return;   // 先关封面上的「移除」蒙层
        if(isOverlayOpen()){
            // 从播放页点进来的作者 / 演员主页：退出时回去接着播
            android.content.Intent back=mAuthorReturn!=null && mListPage==mAuthorReturnPage && mListPage.root.getParent()==mOverlay?mAuthorReturn:null;
            closeOverlay();
            if(back!=null){mAuthorReturn=null;mAuthorReturnPage=null;startActivity(back);}
            return;
        }
        if(mCur==TAB_FEED && !isFeedMasked() && embeddedPlaybackBack())return;
        // 果多：返回键不呼出任何菜单——先给页面一次机会（滚回顶部 / 清空搜索），再回首页，首页再按 = 退出确认
        Page page=mPages[mCur];
        if(page!=null && page.onBack())return;
        if(mCur!=TAB_HOME){switchTab(TAB_HOME,false);Page home=mPages[TAB_HOME];if(home!=null)mRoot.post(home::focusFirst);return;}
        confirmExit();
    }

    /** 显示「退出果多？」确认框。 */
    public void confirmExit(){
        if(mExitDialog!=null && mExitDialog.isShowing())return;
        mExitDialog=ink.pengfei.lvguo.ui.widget.TvDialog.confirm(this,"退出果多？","","退出",this::finish);
    }

    @Override protected boolean isEmbeddedPlaybackHost(){return true;}
    public View feedView(){return embeddedFeedView();}
    public void showFeed(){showEmbeddedPlayback();}
    public void hideFeed(){if(feedIsFullscreen())onPlaybackFullscreenChanged(false);hideEmbeddedPlayback();}
    public void focusFeed(){focusEmbeddedPlayback();}
    @Override protected void focusPlaybackNavigation(){focusNav(TAB_FEED);}
    @Override protected void onPlaybackFullscreenChanged(boolean fullscreen){
        // 果多：没有左侧导航，播放页本来就铺满
    }

    public void setCoverBackground(String url){if(mCoverBackdrop!=null)mCoverBackdrop.showCover(url,false);}
    public void seedCoverBackground(String url){if(mCoverBackdrop!=null)mCoverBackdrop.seed(url);}

    private boolean intentionalRailFocus;
    /** 导航项的显示顺序：首页、刷剧、榜单、分类、我的、设置（和添加顺序一致）。 */
    private List<NavItem> railOrder() { return new ArrayList<>(mNavItems); }

    /** 页面对应的导航项：搜索页没有自己的导航项，算作「首页」。 */
    private static int navIndex(int tab) { return tab == TAB_SEARCH ? TAB_HOME : tab; }
    private NavItem navItem(int tab) { int t = navIndex(tab); for (NavItem it : mNavItems) if (it.index == t) return it; return null; }

    /** 果多：没有左侧导航了。切到该页（需要时），焦点不在页面里才把焦点放回页面。 */
    public void focusNav(int index) {
        if (index >= 0 && index < mPages.length && index != mCur) switchTab(index, false);
        if (mCur == TAB_FEED) { focusFeed(); return; }
        Page page = mCur >= 0 && mCur < mPages.length ? mPages[mCur] : null;
        View f = currentFocus();
        if (page != null && (f == null || !isDescendant(page.root, f))) focusPageRemembered();
    }

    // ------------------------------------------------------------ 果多：顶部导航（替代左侧导航 / 右侧菜单）

    public static final int TOP_NAV_DP = 58;
    private LinearLayout mTopNav;
    private final List<TextView> mTopNavItems = new ArrayList<>();
    private final Map<TextView, Integer> mTopNavTab = new java.util.HashMap<>();
    private boolean mFeedPausedForDetail;
    /** 动作项（不对应页面）：搜索 / 设置 / 手机遥控。 */
    private static final int ACT_SEARCH = -2, ACT_SETTINGS = -3, ACT_PHONE = -4;

    private void buildTopNav() {
        mTopNavItems.clear(); mTopNavTab.clear();
        mTopNav = Ui.row(this);
        mTopNav.setGravity(Gravity.CENTER_VERTICAL);
        mTopNav.setPadding(Ui.dp(this, 44), Ui.dp(this, 12), Ui.dp(this, 44), 0);
        mTopNav.setClipChildren(false);
        mTopNav.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Ui.alpha(Ui.BG, 0xE6), Ui.alpha(Ui.BG, 0x00)}));
        android.widget.ImageView mark = new android.widget.ImageView(this);
        mark.setImageResource(R.drawable.logo_mark);
        mark.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        mTopNav.addView(mark, Ui.lp(Ui.dp(this, 30), Ui.dp(this, 30)));
        TextView brand = Ui.text(this, "果多", 19, Ui.TEXT, true);
        LinearLayout.LayoutParams bl = Ui.lp(-2, -2); bl.leftMargin = Ui.dp(this, 10); bl.rightMargin = Ui.dp(this, 26);
        mTopNav.addView(brand, bl);
        topNavItem("首页", 0, TAB_HOME);
        topNavItem("推荐", 0, TAB_FEED);
        topNavItem("发现", 0, TAB_FILTER);
        topNavItem("榜单", 0, TAB_RANK);
        topNavItem("我的", 0, TAB_ME);
        mTopNav.addView(new View(this), Ui.lp(0, 1, 1));
        topNavItem("搜索", IconView.SEARCH, ACT_SEARCH);
        topNavItem("设置", IconView.SETTING, ACT_SETTINGS);
        topNavItem("手机遥控", IconView.PHONE, ACT_PHONE);
        // 插在详情 / 整页覆盖层下面：打开详情时被盖住，不会压在详情上
        mRoot.addView(mTopNav, mRoot.indexOfChild(mOverlay), new FrameLayout.LayoutParams(-1, Ui.dp(this, TOP_NAV_DP), Gravity.TOP));
        paintTopNav();
    }

    private void topNavItem(String text, int icon, final int tab) {
        final TextView t = Ui.text(this, text, 15, Ui.TEXT_2, false);
        t.setId(View.generateViewId());
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setFocusable(true);
        if (Build.VERSION.SDK_INT >= 26) t.setDefaultFocusHighlightEnabled(false);
        Ui.padding(t, icon != 0 ? 14 : 16, 0, 16, 0);
        if (icon != 0) { Ui.icon(t, icon, Ui.TEXT_2, 16); t.setCompoundDrawablePadding(Ui.dp(this, 6)); }
        t.setOnFocusChangeListener((v, has) -> paintTopNav());
        t.setOnClickListener(v -> openFromTopNav(tab));
        LinearLayout.LayoutParams lp = Ui.lp(-2, Ui.dp(this, 36)); lp.rightMargin = Ui.dp(this, 6);
        mTopNav.addView(t, lp);
        mTopNavItems.add(t); mTopNavTab.put(t, tab);
    }

    /** 顶部导航里对应当前页的那一项：搜索页对应「搜索」，不再算作「首页」。 */
    private int topNavCurrent() { return mCur == TAB_SEARCH ? ACT_SEARCH : navIndex(mCur); }

    /** 当前页：亮白粗体 + 淡玻璃底；聚焦：白底黑字（tvOS 语言）。 */
    private void paintTopNav() {
        if (mTopNav == null) return;
        int cur = topNavCurrent();
        for (TextView t : mTopNavItems) {
            Integer tab = mTopNavTab.get(t);
            boolean on = tab != null && tab == cur || tab != null && tab == ACT_SETTINGS && mCur == TAB_MINE;
            boolean focus = t.hasFocus();
            int fg = focus ? Ui.ON_FOCUS : on ? 0xFFFFFFFF : Ui.TEXT_2;
            t.setBackground(focus ? Ui.pill(this, Ui.FOCUS_FILL) : on ? Ui.pill(this, 0x33FFFFFF) : null);
            t.setTextColor(fg);
            Ui.tintIcons(t, fg);
            t.setTypeface(android.graphics.Typeface.defaultFromStyle(focus || on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        }
    }

    private void setTopNavShown(boolean shown) {
        if (mTopNav == null) return;
        mTopNav.setVisibility(shown ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mContent.getLayoutParams();
        int top = shown ? Ui.dp(this, TOP_NAV_DP) : 0;
        if (lp.topMargin != top) { lp.topMargin = top; mContent.setLayoutParams(lp); }
    }

    private boolean shelfHome(int index) { return index == TAB_HOME && mPages[TAB_HOME] instanceof ink.pengfei.lvguo.ui.page.ShelfPage; }

    /** 专辑架整屏：顶部菜单栏平时藏起来，按上键才浮在专辑架上面（不挤内容）。 */
    public void setTopNavOverlay(boolean shown) {
        if (mTopNav == null || !shelfHome(mCur)) return;
        if (shown == (mTopNav.getVisibility() == View.VISIBLE)) return;
        if (shown) { mTopNav.setVisibility(View.VISIBLE); Ui.enter(mTopNav, 0, -12, 180); }
        else mTopNav.setVisibility(View.GONE);
    }

    /** 焦点放到顶部导航的当前页那一项。 */
    public void focusTopNav() {
        if (mTopNav == null || mTopNav.getVisibility() != View.VISIBLE) return;
        int cur = topNavCurrent();
        for (TextView t : mTopNavItems) {
            Integer tab = mTopNavTab.get(t);
            if (tab != null && (tab == cur || tab == ACT_SETTINGS && mCur == TAB_MINE)) { t.requestFocus(); return; }
        }
        mTopNavItems.get(0).requestFocus();
    }

    private void openFromTopNav(int tab) {
        for (int guard = 0; guard < 64 && isOverlayOpen(); guard++) closeOverlay();
        if (tab == ACT_PHONE) { ink.pengfei.lvguo.remote.Pairing.show(this); return; }
        if (tab == ACT_SEARCH) { openSearch(); return; }
        if (tab == ACT_SETTINGS) { openSettings(); return; }
        if (tab == TAB_FEED) { switchTab(TAB_FEED, false); focusFeed(); return; }
        if (tab != mCur) switchTab(tab, false);
        Page page = mPages[mCur];
        if (page != null) mRoot.post(page::focusFirst);
    }

    /** 播放器玻璃菜单「返回」/ 播放器里按返回键：回到首页。 */
    @Override protected void playbackGoHome() {
        for (int guard = 0; guard < 64 && isOverlayOpen(); guard++) closeOverlay();
        switchTab(TAB_HOME, false);
        Page home = mPages[TAB_HOME];
        if (home != null) mRoot.post(home::focusFirst);
    }

    /** 播放器玻璃菜单「选集」：推荐暂停，打开这部剧的详情页；关掉详情回到推荐接着播。 */
    @Override protected void playbackOpenDetail(String id, String title, String cover) {
        if (mCur == TAB_FEED && mPages[TAB_FEED] != null) { mPages[TAB_FEED].onHide(); mFeedPausedForDetail = true; }
        ink.pengfei.lvguo.model.Series s = new ink.pengfei.lvguo.model.Series();
        s.seriesId = id; s.title = title; s.cover = cover;
        openDetail(s);
    }

    /** 推荐里点作者 / 演员：推荐暂停，关掉主页回到推荐接着播。 */
    @Override protected void playbackOpenAuthor(String id, String name, String avatar) {
        if (mCur == TAB_FEED && mPages[TAB_FEED] != null) { mPages[TAB_FEED].onHide(); mFeedPausedForDetail = true; }
        openAuthor(id, name, avatar);
    }

    public int currentTab() {
        return mCur;
    }

    public void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onPause() {
        mResumed=false;
        mLastWatched=lastWatched();
        mainHandler.removeCallbacks(restWatch);
        super.onPause();
        // 离开界面时释放不必要的位图，回来会从磁盘/内存 LRU 重新取
    }

    @Override
    protected void onDestroy() {
        ink.pengfei.lvguo.net.Session.unlisten(sessionWatcher);
        super.onDestroy();
        if (isFinishing()) {
            ink.pengfei.lvguo.img.ImageLoader.clearMemory();
        }
    }
}
