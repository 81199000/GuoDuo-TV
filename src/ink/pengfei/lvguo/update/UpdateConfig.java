package ink.pengfei.lvguo.update;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

/**
 * 检查更新的唯一配置点。接入其他应用时只改这里（服务地址 / 渠道），
 * 应用 ID 取自运行时包名，版本号取自安装包自身，无需手填。
 */
final class UpdateConfig {
    private UpdateConfig() {}

    /** 果多电视版发布清单：挂在 GitHub 最新 Release 上（附件直链，不占接口次数）。2.2 及更早的版本读 dl.oneduo.app，发版脚本两边都写。 */
    static volatile String MANIFEST = "https://github.com/81199000/GuoDuo-TV/releases/latest/download/latest.json";   // 非 final 仅为测试可替换

    /** 渠道由安装包清单的 lvguo.update.channel 决定（stable / test），默认正式版。 */
    static String channel(Context c) {
        try {
            ApplicationInfo ai = c.getPackageManager().getApplicationInfo(c.getPackageName(), PackageManager.GET_META_DATA);
            String v = ai.metaData == null ? null : ai.metaData.getString("lvguo.update.channel");
            if (v != null && v.matches("[a-z][a-z0-9_-]{0,19}")) return v;
        } catch (Throwable ignored) { }
        return "stable";
    }
    /** 自动检查的最短间隔（测试渠道 1 分钟，方便反复验证更新流程）。 */
    static long checkInterval(Context c) {
        return "test".equals(channel(c)) ? 60_000L : CHECK_INTERVAL_MS;
    }
    static final long CHECK_INTERVAL_MS = 10 * 60_000L;
    static final int CONNECT_TIMEOUT_MS = 10_000, READ_TIMEOUT_MS = 20_000;
    /** 连不上时告诉用户去哪下（电视上点不了网页）。 */
    static final String WEB = "github.com/81199000/GuoDuo-TV/releases";
}
