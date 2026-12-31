package ink.pengfei.lvguo.care;

import android.os.SystemClock;

/**
 * 定时关闭（同手机版）：到点，或再看完几集后暂停。
 * 全局一份，换集、换剧都不丢；不跨 App 重启。只在主线程用。
 */
public final class SleepTimer {
    public static final int[] MINUTES = {15, 30, 60, 90};
    public static final int[] EPISODES = {1, 2, 3, 5};

    private static int minutes, episodes, episodesLeft;
    private static long endAt;

    private SleepTimer() {}

    public static boolean active() { return minutes > 0 || episodes > 0; }
    /** 选的是几分钟后 / 看完几集；没选这一种 = 0 */
    public static int minutes() { return minutes; }
    public static int episodes() { return episodes; }

    public static void off() { minutes = 0; episodes = 0; episodesLeft = 0; endAt = 0; }
    /** 按开机时长算：改系统时间、待机都不影响 */
    public static void minutes(int value) { off(); minutes = value; endAt = SystemClock.elapsedRealtime() + value * 60_000L; }
    public static void episodes(int value) { off(); episodes = value; episodesLeft = value; }

    /** 分钟那种到点了 */
    public static boolean due() { return minutes > 0 && SystemClock.elapsedRealtime() >= endAt; }

    /** 过点多久了（毫秒） */
    public static long lateMs() { return minutes > 0 ? SystemClock.elapsedRealtime() - endAt : 0; }

    /** 一集放完时调；返回 true = 该停了，别接着放下一集 */
    public static boolean episodeEnded() {
        if (episodes <= 0) return false;
        if (--episodesLeft > 0) return false;
        off();
        return true;
    }

    /** 菜单上那行小字 */
    public static String label() {
        if (minutes > 0) return "剩 " + Math.max(1, (endAt - SystemClock.elapsedRealtime() + 59_999) / 60_000) + " 分";
        if (episodes > 0) return episodesLeft <= 1 ? "本集后停" : "剩 " + episodesLeft + " 集";
        return "";
    }
}
