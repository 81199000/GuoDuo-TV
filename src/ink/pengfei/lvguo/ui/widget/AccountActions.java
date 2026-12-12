package ink.pengfei.lvguo.ui.widget;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

import ink.pengfei.lvguo.net.Accounts;
import ink.pengfei.lvguo.net.Session;

import java.util.List;

/** 多账号的共用动作：切换、添加、开机询问（「我的」页和启动时共用）。 */
public final class AccountActions {
    private AccountActions() {}

    private static boolean askedThisProcess;

    /** 点一下已存账号：当前号不动，过期号去重新扫码，其他号直接切换。 */
    public static void open(Activity host, Accounts.Entry e) {
        if (host == null || e == null) return;
        if (e.expired) { rescan(host); return; }
        if (e.id.equals(Accounts.activeId()) && Session.loggedIn()) {
            toast(host, "正在使用「" + e.displayName() + "」");
            return;
        }
        if (Session.loggedIn() && !Accounts.currentSaved()) { toast(host, "正在读取当前账号，请稍后再试"); return; }
        toast(host, "正在切换到「" + e.displayName() + "」…");
        host.getWindow().getDecorView().postDelayed(() -> Accounts.switchTo(host, e.id), 300);
    }

    /** 添加账号：当前号另存一份后打开扫码页；扫完自动切到新号，原来的号保留在列表里。 */
    public static void add(Activity host) {
        if (Session.loggedIn() && !Accounts.currentSaved()) { toast(host, "正在读取当前账号，请稍后再试"); return; }
        if (Accounts.full()) { toast(host, "最多保存 " + Accounts.MAX + " 个账号，请先移除一个"); return; }
        start(host);
    }

    /** 过期的号：扫码重新登录同一个号，登录后自动切过去。 */
    private static void rescan(Activity host) {
        toast(host, "该账号登录已过期，请用对应手机重新扫码");
        start(host);
    }

    private static void start(Activity host) {
        if (Session.loggedIn()) Accounts.beginAdd(); else Accounts.cancelAdd();
        host.startActivity(new Intent(host, ink.pengfei.lvguo.ui.LoginActivity.class));
    }

    /** 开机先问谁在看（设置开启且存了两个以上账号时，每次启动问一次；刚切换过的这次不问）。 */
    public static void maybeAskOnStart(Activity host) {
        if (askedThisProcess || !Accounts.askOnStart() || Accounts.switchedThisLaunch()) return;
        List<Accounts.Entry> list = Accounts.list();
        if (list.size() < 2) return;
        askedThisProcess = true;
        String active = Accounts.activeId();
        String[] names = new String[list.size()];
        int selected = -1;
        for (int i = 0; i < list.size(); i++) {
            Accounts.Entry e = list.get(i);
            names[i] = e.displayName() + (e.expired ? "（已过期）" : "");
            if (e.id.equals(active)) selected = i;
        }
        TvDialog.choose(host, "谁在看？", "选一个账号，观看记录和收藏跟着账号走", names, selected, null, i -> open(host, list.get(i)));
    }

    private static void toast(Activity host, String s) {
        Toast.makeText(host, s, Toast.LENGTH_SHORT).show();
    }
}
