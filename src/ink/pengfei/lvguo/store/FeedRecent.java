package ink.pengfei.lvguo.store;

import ink.pengfei.lvguo.App;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;

/** 推荐里最近刷到过的剧（跨次保存，最多 300 部）：再出现就跳过，避免每次进推荐都是同一批。 */
public final class FeedRecent {
    private static final String KEY = "feed_recent_ids";
    private static final int MAX = 300;
    private static LinkedHashSet<String> ids;

    private FeedRecent() {}

    private static LinkedHashSet<String> load() {
        if (ids == null) {
            ids = new LinkedHashSet<>();
            String raw = App.prefs() == null ? "" : App.prefs().getString(KEY, "");
            if (raw != null && !raw.isEmpty()) ids.addAll(Arrays.asList(raw.split(",")));
        }
        return ids;
    }

    public static synchronized boolean has(String id) {
        return id != null && load().contains(id);
    }

    public static synchronized void mark(String id) {
        if (id == null || id.isEmpty()) return;
        LinkedHashSet<String> s = load();
        s.remove(id);
        s.add(id);
        while (s.size() > MAX) s.remove(s.iterator().next());
        if (App.prefs() != null) App.prefs().edit().putString(KEY, String.join(",", new ArrayList<>(s))).apply();
    }

    public static synchronized void clear() {
        load().clear();
        if (App.prefs() != null) App.prefs().edit().remove(KEY).apply();
    }
}
