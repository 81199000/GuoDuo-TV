package ink.pengfei.lvguo.ui.page;

import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.img.ImageLoader;
import ink.pengfei.lvguo.net.Authors;
import ink.pengfei.lvguo.net.Follows;
import ink.pengfei.lvguo.ui.IconView;
import ink.pengfei.lvguo.ui.Ui;
import ink.pengfei.lvguo.ui.widget.FollowAction;
import ink.pengfei.lvguo.ui.widget.RoundFrame;

/** 作者主页：头像、粉丝数、关注按钮，下面是全部作品（滚到底自动翻页）。 */
public class AuthorPage extends ListPage {
    private final String userId, name, avatarUrl;
    private ImageView avatar;
    private TextView stats, intro, followBtn;
    private boolean profileStarted;
    private final Runnable followChanged = () -> { if (followBtn != null) paintFollow(); };

    public AuthorPage(String userId, String name, String avatarUrl) {
        super(name, source(userId), null);
        this.userId = userId; this.name = name; this.avatarUrl = avatarUrl;
    }
    private static Source source(String userId) {
        final String[] cursor = {""};   // 接口的游标是字符串，放在这里往下带
        return at -> {
            Authors.Works w = Authors.works(userId, cursor[0]);
            cursor[0] = w.cursor;
            return new Chunk(w.items, at + w.items.size(), w.more);
        };
    }
    public String userId() { return userId; }

    @Override protected void buildHeader(LinearLayout col, TextView count) {
        LinearLayout head = Ui.row(ctx);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClipChildren(false);
        RoundFrame frame = new RoundFrame(ctx, 44);
        frame.setBackground(Ui.round(ctx, Ui.SURFACE, 44));
        avatar = new ImageView(ctx);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(avatar, new FrameLayout.LayoutParams(-1, -1));
        head.addView(frame, Ui.lp(Ui.dp(ctx, 88), Ui.dp(ctx, 88)));

        LinearLayout info = Ui.column(ctx);
        LinearLayout.LayoutParams il = Ui.lp(0, -2, 1); il.leftMargin = Ui.dp(ctx, 20); il.rightMargin = Ui.dp(ctx, 24);
        head.addView(info, il);
        TextView title = Ui.ellipsis(ctx, name, 26, Ui.TEXT, 1);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        info.addView(title, Ui.lp(-1, -2));
        LinearLayout line = Ui.row(ctx);
        LinearLayout.LayoutParams ll = Ui.lp(-1, -2); ll.topMargin = Ui.dp(ctx, 8);
        info.addView(line, ll);
        stats = Ui.text(ctx, "", 14, Ui.TEXT_2, false);
        line.addView(stats, Ui.lp(-2, -2));
        count.setTextSize(14);
        LinearLayout.LayoutParams kl = Ui.lp(-2, -2); kl.leftMargin = Ui.dp(ctx, 18);
        line.addView(count, kl);
        intro = Ui.ellipsis(ctx, "", 13, Ui.TEXT_3, 1);
        intro.setVisibility(View.GONE);
        LinearLayout.LayoutParams nl = Ui.lp(-1, -2); nl.topMargin = Ui.dp(ctx, 8);
        info.addView(intro, nl);

        followBtn = Ui.action(ctx, "关注", IconView.PLUS, false);
        followBtn.setOnFocusChangeListener((v, has) -> paintFollow());
        followBtn.setOnClickListener(v -> FollowAction.toggle(host, userId, name));
        head.addView(followBtn, Ui.lp(Ui.dp(ctx, 128), Ui.dp(ctx, 46)));
        col.addView(head, Ui.lp(-1, -2));
        paintFollow();
        Follows.listen(followChanged);
    }

    @Override protected void focusHeader() { if (followBtn != null) followBtn.requestFocus(); }

    @Override public void onShow() {
        super.onShow();
        if (profileStarted) return;
        profileStarted = true;
        // 页面挂上屏幕后再加载：图片加载器会丢掉不可见控件的请求
        if (avatarUrl != null && !avatarUrl.isEmpty()) ImageLoader.load(avatarUrl, avatar, Ui.dp(ctx, 88), Ui.dp(ctx, 88));
        final int mark = Follows.mark();
        App.io().execute(() -> {
            try {
                Authors.Profile p = Authors.profile(userId);
                host.runOnUiThread(() -> {
                    stats.setText(amount(p.fans) + " 粉丝   ·   " + amount(p.likes) + " 获赞");
                    if (!p.intro.isEmpty()) { intro.setText(p.intro.replace('\n', ' ')); intro.setVisibility(View.VISIBLE); }
                    if ((avatarUrl == null || avatarUrl.isEmpty()) && !p.avatar.isEmpty())
                        ImageLoader.load(p.avatar, avatar, Ui.dp(ctx, 88), Ui.dp(ctx, 88));
                    Follows.settle(userId, p.followed, mark);   // 期间按过关注就不覆盖
                });
            } catch (Exception e) {
                android.util.Log.w("AuthorPage", "profile failed: " + e.getMessage());
            }
        });
    }

    private void paintFollow() { FollowAction.paint(followBtn, userId); }

    private static String amount(long n) {
        if (n >= 100000000L) return String.format(java.util.Locale.US, "%.1f亿", n / 100000000d);
        if (n >= 10000L) return String.format(java.util.Locale.US, "%.1f万", n / 10000d);
        return String.valueOf(n);
    }
}
