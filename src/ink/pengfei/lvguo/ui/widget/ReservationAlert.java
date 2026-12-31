package ink.pengfei.lvguo.ui.widget;

import android.app.Activity;
import android.view.View;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.net.Account;
import ink.pengfei.lvguo.net.Session;
import ink.pengfei.lvguo.store.Store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 预约的剧上线了：打开果多 / 回到首页时弹一次，可以直接播放。每个账号每部只提醒一次。 */
public final class ReservationAlert {
    private ReservationAlert() {}

    private static final long CHECK_EVERY_MS = 10 * 60_000L, RECENT_MS = 3 * 24 * 3600_000L;
    private static final int MAX_ROWS = 6;

    public interface CanShow { boolean allowed(); }

    // 以下只在主线程读写
    private static long checkedAt, checkedGeneration = -1;
    private static boolean checking;
    private static List<Account.Entry> pending = new ArrayList<>();

    public static void check(Activity host, CanShow canShow) {
        if (!Session.loggedIn()) return;
        final long generation = Session.generation();
        final String uid = Session.profile().uid;
        if (uid == null || uid.isEmpty()) return;
        if (generation != checkedGeneration) { pending = new ArrayList<>(); checkedAt = 0; checkedGeneration = generation; }
        if (!pending.isEmpty()) { showIfAllowed(host, uid, canShow); return; }
        long now = android.os.SystemClock.elapsedRealtime();
        if (checking || checkedAt > 0 && now - checkedAt < CHECK_EVERY_MS) return;
        checking = true;
        App.io().execute(() -> {
            List<Account.Entry> fresh = null;
            try { fresh = unseen(uid, Account.reservations(true).items); }
            catch (Exception e) { android.util.Log.w("ReservationAlert", "check failed: " + e.getMessage()); }
            final List<Account.Entry> found = fresh;
            host.runOnUiThread(() -> {
                checking = false;
                if (found == null || generation != Session.generation()) return;   // 失败不记时间，下次回到首页再查
                checkedAt = android.os.SystemClock.elapsedRealtime();
                pending = found;
                if (!found.isEmpty()) showIfAllowed(host, uid, canShow);
            });
        });
    }

    private static String key(String uid) { return "reserve_alerted_" + uid; }

    private static List<Account.Entry> unseen(String uid, List<Account.Entry> online) {
        Set<String> seen = App.prefs().getStringSet(key(uid), null);
        // 第一次用：早就上线的不翻旧账，只提醒最近三天的
        boolean first = seen == null;
        Set<String> watched = new HashSet<>();
        for (Store.Item it : Store.history()) watched.add(it.seriesId);
        List<Account.Entry> out = new ArrayList<>();
        Set<String> silent = new HashSet<>();
        for (Account.Entry e : online) {
            if (!first && seen.contains(e.seriesId)) continue;
            long ms = e.time > 10_000_000_000L ? e.time : e.time * 1000L;
            boolean old = first && System.currentTimeMillis() - ms > RECENT_MS;
            if (old || watched.contains(e.seriesId)) silent.add(e.seriesId); else out.add(e);
        }
        if (first || !silent.isEmpty()) remember(uid, silent);
        return out;
    }

    private static synchronized void remember(String uid, Set<String> ids) {
        Set<String> all = new HashSet<>(App.prefs().getStringSet(key(uid), new HashSet<>()));
        all.addAll(ids);
        App.prefs().edit().putStringSet(key(uid), all).apply();
    }

    private static void showIfAllowed(Activity host, String uid, CanShow canShow) {
        if (host.isFinishing() || host.isDestroyed() || !canShow.allowed()) return;   // 留着，下次回到首页再弹
        final List<Account.Entry> items = pending;
        pending = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Account.Entry e : items) ids.add(e.seriesId);
        remember(uid, ids);

        final int rows = Math.min(MAX_ROWS, items.size());
        String[] options = new String[rows + 1];
        for (int i = 0; i < rows; i++) options[i] = rows == 1 ? "立即观看" : "《" + items.get(i).title + "》";
        options[rows] = "以后再看";
        String title = items.size() == 1 ? "《" + items.get(0).title + "》上线了" : "你预约的 " + items.size() + " 部剧上线了";
        String hint = items.size() == 1 ? "你预约的剧可以看了，也能在「我的 → 我的预约」里找到。" : "选一部直接播放，全部在「我的 → 我的预约」里。";
        final View focus = host.getCurrentFocus();
        TvDialog.choose(host, title, hint, options, -1, focus, index -> {
            if (index >= rows) { if (focus != null) focus.post(focus::requestFocus); return; }
            Account.Entry e = items.get(index);
            Store.Item it = new Store.Item();
            it.seriesId = e.seriesId; it.title = e.title; it.cover = e.cover; it.lastEpisode = 1;
            ResumePrompt.play(host, it);
        });
    }
}
