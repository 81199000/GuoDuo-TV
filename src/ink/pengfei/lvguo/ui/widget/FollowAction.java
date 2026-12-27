package ink.pengfei.lvguo.ui.widget;

import android.widget.TextView;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.net.Authors;
import ink.pengfei.lvguo.net.Follows;
import ink.pengfei.lvguo.net.Session;
import ink.pengfei.lvguo.ui.IconView;
import ink.pengfei.lvguo.ui.RootActivity;
import ink.pengfei.lvguo.ui.Ui;

/** 关注按钮的画法和点击：没登录先提示登录，取消关注要确认，失败提示原因。 */
public final class FollowAction {
    private FollowAction() {}
    private static boolean busy;

    public static void paint(TextView b, String id) {
        boolean on = Follows.on(id);
        b.setText(on ? "已关注" : "关注");
        Ui.icon(b, on ? IconView.CHECK : IconView.PLUS, Ui.TEXT, 18);
        Ui.buttonState(b, b.hasFocus(), on);
    }
    public static void toggle(RootActivity host, String id, String name) {
        if (busy || id == null || id.isEmpty()) return;
        if (!Session.loggedIn()) { LoginPrompt.showForFeature(host, "登录后可关注，和手机红果同步。"); return; }
        if (Follows.on(id)) TvDialog.confirm(host, "取消关注？", "不再关注「" + name + "」。", "取消关注", () -> apply(host, id, false));
        else apply(host, id, true);
    }
    private static void apply(RootActivity host, String id, boolean on) {
        if (busy) return;
        busy = true;
        App.pool().execute(() -> {
            String err = null;
            try { Authors.follow(id, on); }
            catch (Exception e) { err = e.getMessage() == null ? "操作失败，稍后再试" : e.getMessage(); }
            final String error = err;
            host.runOnUiThread(() -> {
                busy = false;
                if (error != null) { android.util.Log.w("GuoDuo", "follow failed on=" + on + ": " + error); host.toast(error); return; }
                Follows.edit(id, on);
                host.toast(on ? "已关注" : "已取消关注");
            });
        });
    }
}
