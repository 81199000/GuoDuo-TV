package ink.pengfei.lvguo.net;

import ink.pengfei.lvguo.App;
import ink.pengfei.lvguo.core.CoreBridge;
import ink.pengfei.lvguo.store.Store;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 本地剧库与 Core 云端账号库双向同步协调器。
 */
public final class LibrarySync implements Store.Sync {
    private static final ExecutorService SYNC_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lvguo-sync");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean initialized;
    private static volatile boolean historyLoaded;
    private static volatile boolean historyOk;
    private static final List<HistoryReady> HISTORY_WAITERS = new ArrayList<>();

    public interface HistoryReady {
        void finished(boolean success);
    }

    private LibrarySync() {}

    public static synchronized void init() {
        if (initialized) return;
        initialized = true;
        Store.setSync(new LibrarySync());
        SYNC_POOL.execute(() -> {
            Session.refreshFromCore();
            pullSyncInternal();
        });
    }

    public static void keepAlive() {
        SYNC_POOL.execute(Session::refreshFromCore);
    }

    public static void keepAliveIfStale() {
        SYNC_POOL.execute(Session::refreshFromCore);
    }

    public static void preloadHistory() {
        SYNC_POOL.execute(LibrarySync::pullSyncInternal);
    }

    public static synchronized boolean historyReady() {
        return historyLoaded;
    }

    public static void whenHistoryReady(HistoryReady callback) {
        if (callback == null) return;
        boolean done;
        boolean ok;
        synchronized (LibrarySync.class) {
            done = historyLoaded;
            ok = historyOk;
            if (!done) HISTORY_WAITERS.add(callback);
        }
        if (done) callback.finished(ok);
    }

    public static void pull() {
        SYNC_POOL.execute(LibrarySync::pullSyncInternal);
    }

    /** 云端进度上报节流：同一部剧同一集 60s 最多报一次；本地进度照常每 5s 落盘不受影响。 */
    private static final long UPLOAD_GAP_MS = 60_000L;
    private static final java.util.Map<String, long[]> LAST_UPLOAD = new java.util.HashMap<>();   // seriesId → {时刻, 集}
    private static final java.util.Map<String, Object[]> HELD = new java.util.LinkedHashMap<>();  // 节流期内最新一条，等下次补报

    /** 暂停 / 退出 / 换剧时把节流期内攒着的最新进度补报上去。 */
    public static void flushProgress() {
        List<Object[]> due;
        synchronized (LibrarySync.class) {
            due = new ArrayList<>(HELD.values());
            HELD.clear();
            long now = android.os.SystemClock.elapsedRealtime();
            for (Object[] a : due) LAST_UPLOAD.put((String) a[0], new long[]{now, (Integer) a[2]});
        }
        for (Object[] a : due) upload((String) a[0], (String) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4]);
    }

    private static void upload(String seriesId, String vid, int episodeIndex, int positionMs, int durationMs) {
        SYNC_POOL.execute(() -> {
            try {
                Account.uploadProgress(seriesId, vid, episodeIndex, positionMs, durationMs, 0);
                android.util.Log.i("GDFEED", "report ok series=" + seriesId + " ep=" + episodeIndex + " pos=" + positionMs);
            } catch (Throwable e) { android.util.Log.i("GDFEED", "report fail series=" + seriesId + " " + e.getClass().getSimpleName()); }
        });
    }

    public static synchronized String historyClearStatus(long id) {
        return "done";
    }

    private static void pullSyncInternal() {
        boolean ok = false;
        long gen = Session.generation();
        try {
            List<Account.Entry> hist = Account.history(120);
            Store.replaceFromCloudIfCurrent("history", hist, gen);
            if (Session.loggedIn()) {
                List<Account.Entry> favs = Account.favorites();
                Store.replaceFromCloudIfCurrent("fav", favs, gen);
            }
            ok = true;
        } catch (Throwable ignored) {}
        // 云端历史 / 收藏写回本地后通知可见页面重画（首页「继续观看」靠这个刷新）
        Store.notifyChanged();

        List<HistoryReady> waiters;
        synchronized (LibrarySync.class) {
            historyLoaded = true;
            historyOk = ok;
            waiters = new ArrayList<>(HISTORY_WAITERS);
            HISTORY_WAITERS.clear();
        }
        for (HistoryReady cb : waiters) {
            try { cb.finished(ok); } catch (RuntimeException ignored) {}
        }
    }

    @Override
    public void favorite(String seriesId, boolean add) {
        if (OtherSources.is(seriesId)) return;   // 西饭 / 河马只记在本机（红果云端不认这些 id）
        SYNC_POOL.execute(() -> {
            try {
                if (Session.loggedIn()) Account.setFavorite(seriesId, add);
            } catch (Throwable ignored) {}
        });
    }

    @Override
    public void historyDeleted(List<Store.Item> entries) {
        SYNC_POOL.execute(() -> {
            try {
                Account.deleteHistory(entries);
            } catch (Throwable ignored) {}
        });
    }

    @Override
    public long historyCleared(List<Store.Item> localEntries, long requestedAt) {
        historyDeleted(localEntries);
        return System.currentTimeMillis();
    }

    @Override
    public void progress(String seriesId, String vid, int episodeIndex, int positionMs, int durationMs) {
        if (OtherSources.is(seriesId)) return;
        boolean now;
        List<Object[]> others = new ArrayList<>();
        synchronized (LibrarySync.class) {
            long t = android.os.SystemClock.elapsedRealtime();
            long[] last = LAST_UPLOAD.get(seriesId);
            now = last == null || last[1] != episodeIndex || t - last[0] >= UPLOAD_GAP_MS;
            // 换到别的剧了：上一部攒着的最终进度先补报
            for (java.util.Iterator<java.util.Map.Entry<String, Object[]>> it = HELD.entrySet().iterator(); it.hasNext(); ) {
                java.util.Map.Entry<String, Object[]> e = it.next();
                if (!e.getKey().equals(seriesId)) { others.add(e.getValue()); LAST_UPLOAD.put(e.getKey(), new long[]{t, (Integer) e.getValue()[2]}); it.remove(); }
            }
            if (now) { LAST_UPLOAD.put(seriesId, new long[]{t, episodeIndex}); HELD.remove(seriesId); }
            else HELD.put(seriesId, new Object[]{seriesId, vid, episodeIndex, positionMs, durationMs});
        }
        for (Object[] a : others) upload((String) a[0], (String) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4]);
        if (now) upload(seriesId, vid, episodeIndex, positionMs, durationMs);
    }
}
