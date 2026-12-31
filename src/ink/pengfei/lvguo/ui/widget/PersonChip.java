package ink.pengfei.lvguo.ui.widget;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import ink.pengfei.lvguo.img.ImageLoader;
import ink.pengfei.lvguo.ui.Ui;

/** 作者 / 演职员胶囊：头像 + 名字 + 角色，按确定进主页。详情页和播放页的选集面板共用。 */
public final class PersonChip {
    private PersonChip() {}

    public static View create(Context ctx, String name, String avatar, String role, Runnable open) {
        LinearLayout chip = Ui.row(ctx);
        chip.setId(View.generateViewId());
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setFocusable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) chip.setDefaultFocusHighlightEnabled(false);   // 系统高亮是方的，会露出四个角
        chip.setPadding(Ui.dp(ctx, 5), 0, Ui.dp(ctx, 16), 0);
        RoundFrame frame = new RoundFrame(ctx, 17);
        frame.setBackground(Ui.round(ctx, Ui.SURFACE, 17));
        ImageView face = new ImageView(ctx);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(face, new FrameLayout.LayoutParams(-1, -1));
        chip.addView(frame, Ui.lp(Ui.dp(ctx, 34), Ui.dp(ctx, 34)));
        TextView label = Ui.text(ctx, name, 14, Ui.TEXT, false);
        label.setMaxLines(1); label.setMaxWidth(Ui.dp(ctx, 170)); label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ll = Ui.lp(-2, -2); ll.leftMargin = Ui.dp(ctx, 9);
        chip.addView(label, ll);
        TextView sub = Ui.text(ctx, role == null ? "" : role, 12, Ui.TEXT_3, false);
        sub.setMaxLines(1); sub.setMaxWidth(Ui.dp(ctx, 120)); sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setVisibility(role == null || role.isEmpty() ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams sl = Ui.lp(-2, -2); sl.leftMargin = Ui.dp(ctx, 7);
        chip.addView(sub, sl);
        chip.setBackground(Ui.pill(ctx, Ui.FILL_2));
        chip.setContentDescription(name + "，进入主页");
        chip.setOnFocusChangeListener((v, has) -> {
            v.setBackground(Ui.pill(ctx, has ? Ui.FOCUS_FILL : Ui.FILL_2));
            label.setTextColor(has ? Ui.ON_FOCUS : Ui.TEXT);
            sub.setTextColor(has ? Ui.ON_FOCUS : Ui.TEXT_3);
        });
        chip.setOnClickListener(v -> open.run());
        // 图片加载器会丢掉没挂上屏幕的控件，等排好再加载
        if (avatar != null && !avatar.isEmpty()) chip.post(() -> ImageLoader.load(avatar, face, Ui.dp(ctx, 34), Ui.dp(ctx, 34)));
        return chip;
    }
}
