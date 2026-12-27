package ink.pengfei.lvguo.net;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 关注状态：详情页和个人主页共用一份，一处点了另一处跟着变。只在主线程用。 */
public final class Follows {
    private Follows() {}
    private static final Map<String, Boolean> states = new HashMap<>();
    private static final List<WeakReference<Runnable>> listeners = new ArrayList<>();
    /** 用户点关注 / 换号都算一次改动：改动前发出去的查询，回来就作废 */
    private static int edits;
    private static long account = Session.generation();

    private static void sync() {
        long now = Session.generation();
        if (now != account) { account = now; edits++; states.clear(); }
    }
    public static boolean on(String id) { sync(); return Boolean.TRUE.equals(states.get(id)); }
    public static int mark() { sync(); return edits; }
    public static void settle(String id, boolean on, int mark) {
        sync();
        if (mark != edits) return;
        states.put(id, on); changed();
    }
    public static void edit(String id, boolean on) { sync(); edits++; states.put(id, on); changed(); }
    /** 弱引用：监听方自己要留住这个 Runnable */
    public static void listen(Runnable r) { listeners.add(new WeakReference<>(r)); }
    private static void changed() {
        for (WeakReference<Runnable> w : new ArrayList<>(listeners)) {
            Runnable r = w.get();
            if (r == null) listeners.remove(w); else r.run();
        }
    }
}
