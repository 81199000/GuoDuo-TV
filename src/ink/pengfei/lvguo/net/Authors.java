package ink.pengfei.lvguo.net;

import ink.pengfei.lvguo.core.CoreBridge;
import ink.pengfei.lvguo.model.Series;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 作者（出品方）主页：资料、作品列表、关注。 */
public final class Authors {
    private Authors() {}

    public static final class Profile {
        public String name = "", avatar = "", intro = "";
        public long fans, likes;
        public boolean canFollow = true, followed;
    }
    public static final class Works {
        public List<Series> items;
        public String cursor = "";
        public boolean more;
    }

    /** 演职员：真人剧是演员，AI 剧 / 漫剧是角色，都有主页、能关注。 */
    public static final class Person {
        public String id = "", name = "", avatar = "", role = "", group = "";
        /** 接口没给关系时是 null；列表给的不一定准，以 profile() 为准。 */
        public Boolean followed;
    }
    public static final class People {
        public Person author;   // 出品方，可能没有
        public final List<Person> cast = new ArrayList<>();
    }

    private static final List<String> GROUPS = Arrays.asList("主演", "配角", "客串", "参演", "导演", "编剧");
    private static int order(Person p) { int n = GROUPS.indexOf(p.group); return n < 0 ? GROUPS.size() : n; }

    public static People people(String seriesId) throws Exception {
        JSONObject res = CoreBridge.call("celebrity.list", new JSONObject().put("listType", "creators")
                .put("seriesId", seriesId).put("count", 30).put("forceRefresh", true));
        People out = new People();
        Map<String, Person> seen = new LinkedHashMap<>();
        JSONArray items = res.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            Person p = new Person();
            p.id = text(o, "userId"); p.name = text(o, "name"); p.avatar = text(o, "avatar"); p.group = text(o, "role");
            if (p.id.isEmpty() || "0".equals(p.id) || p.name.isEmpty()) continue;
            if (!o.isNull("followed")) p.followed = o.optBoolean("followed");
            if (p.group.contains("出品")) { if (out.author == null) out.author = p; continue; }
            Person old = seen.get(p.id);
            if (old != null) {   // 自导自演的只列一次
                if (!p.group.isEmpty() && !old.role.contains(p.group)) old.role += " / " + p.group;
                continue;
            }
            p.role = text(o, "roleText");
            if (p.role.isEmpty()) p.role = p.group;
            seen.put(p.id, p);
        }
        out.cast.addAll(seen.values());
        out.cast.sort((a, b) -> Integer.compare(order(a), order(b)));
        return out;
    }

    public static Profile profile(String userId) throws Exception {
        JSONObject res = CoreBridge.call("user.profile", new JSONObject().put("userId", userId).put("forceRefresh", true));
        JSONObject box = res.optJSONObject("profile");
        JSONObject user = box == null ? null : box.optJSONObject("ugc_user");
        if (user == null) throw new IOException("作者资料为空");
        Profile p = new Profile();
        JSONObject base = user.optJSONObject("base_info");
        if (base != null) {
            p.name = text(base, "user_name");
            p.avatar = text(base, "expand_user_avatar");
            p.intro = text(base, "description");
        }
        JSONObject rel = user.optJSONObject("user_relation");
        if (rel != null) {
            p.fans = rel.optLong("fans_num");
            p.likes = rel.optLong("recv_digged_count");
            p.canFollow = rel.optBoolean("can_follow", true);
            int type = rel.optInt("relation_type", 1);
            p.followed = type == 2 || type == 4;   // 1 没关系 / 2 已关注 / 3 对方关注了我 / 4 互相关注
            android.util.Log.i("Authors", "relation_type=" + type);
        }
        return p;
    }

    public static Works works(String userId, String cursor) throws Exception {
        JSONObject res = CoreBridge.call("user.works", new JSONObject().put("userId", userId).put("cursor", cursor));
        Works w = new Works();
        w.items = Repo.parseSeriesList(res.optJSONArray("items"));
        w.cursor = res.optString("cursor");
        w.more = res.optBoolean("hasMore") && !w.cursor.isEmpty() && !w.cursor.equals(cursor);
        return w;
    }

    public static void follow(String userId, boolean follow) throws Exception {
        CoreBridge.call("user.follow", new JSONObject().put("userId", userId).put("follow", follow));
    }

    private static String text(JSONObject o, String key) { return o.isNull(key) ? "" : o.optString(key).trim(); }
}
