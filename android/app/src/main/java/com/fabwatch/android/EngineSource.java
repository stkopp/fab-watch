package com.fabwatch.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class EngineSource {
    record Version(int major, int minor, int patch) implements Comparable<Version> {
        @Override public int compareTo(Version other) {
            int majorOrder = Integer.compare(major, other.major);
            if (majorOrder != 0) return majorOrder;
            int minorOrder = Integer.compare(minor, other.minor);
            return minorOrder == 0 ? Integer.compare(patch, other.patch) : minorOrder;
        }
        @Override public String toString() { return major + "." + minor + "." + patch; }
        static Version parse(String saved) {
            String[] parts = saved.split("\\.");
            return new Version(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        }
    }
    record Release(String kind, Version version) {}
    record Topic(Release release, String title, long id, long date) {}

    private static final Pattern HOTFIX = Pattern.compile(
            "(?:Unreal Engine\\s+)?(\\d+)\\.(\\d+)\\.(\\d+)\\s+Hotfix\\s+(?:Released|is now available)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PREVIEW = Pattern.compile(
            "Unreal Engine\\s+(\\d+)\\.(\\d+)\\s+(?:MegaJam\\s+)?Preview(?:\\s+(\\d+))?(?:\\s+(?:Released|is now available))?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RELEASE = Pattern.compile(
            "Unreal Engine\\s+(\\d+)(?:\\.(\\d+))?(?:\\.0)?\\s+(?:Released|is now available)", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNRECOGNIZED = Pattern.compile(
            "^Unreal Engine\\s+\\d+(?:\\.\\d+).*\\b(released|available|preview|hotfix)\\b", Pattern.CASE_INSENSITIVE);

    static Release classify(String raw) {
        String title = raw.trim().replaceFirst("!+$", "");
        Matcher m = HOTFIX.matcher(title);
        if (m.matches()) return new Release("hotfix", new Version(number(m,1), number(m,2), number(m,3)));
        m = PREVIEW.matcher(title);
        if (m.matches()) return new Release("preview", new Version(number(m,1), number(m,2), number(m,3)));
        m = RELEASE.matcher(title);
        if (m.matches()) return new Release("release", new Version(number(m,1), number(m,2), 0));
        return null;
    }

    private static int number(Matcher matcher, int group) {
        return matcher.group(group) == null ? 0 : Integer.parseInt(matcher.group(group));
    }

    static void check(WatchStore db, Sources.Fetch fetch, boolean hotfix, long time) throws Exception {
        List<String> kinds = hotfix ? List.of("release", "preview", "hotfix") : List.of("release", "preview");
        long cutoff = time;
        for (String kind : kinds) {
            long last = db.time(Settings.ENGINE, "checked:" + kind);
            cutoff = Math.min(cutoff, last == 0 ? time - Duration.ofDays(365).toMillis()
                    : last - Duration.ofDays(1).toMillis());
        }
        List<Topic> topics = scan(fetch, cutoff);
        Map<String, String> state = new LinkedHashMap<>();
        List<Event> found = new ArrayList<>();
        for (String kind : kinds) {
            String saved = db.meta(Settings.ENGINE, "version:" + kind, "");
            Version highest = saved.isEmpty() ? null : Version.parse(saved);
            boolean quiet = highest == null;
            for (Topic topic : topics) {
                Release release = topic.release();
                if (!kind.equals(release.kind()) || (highest != null && release.version().compareTo(highest) <= 0)) continue;
                highest = release.version();
                String version = switch (kind) {
                    case "release" -> highest.major() + "." + highest.minor();
                    case "preview" -> highest.major() + "." + highest.minor()
                            + (highest.patch() > 0 ? " Preview " + highest.patch() : " Preview");
                    default -> highest + " Hotfix";
                };
                found.add(new Event(Settings.ENGINE, kind + ":" + highest, kind, "Unreal Engine " + version,
                        topic.title(), Sources.FORUM + "/t/" + topic.id(), topic.date(), 0, quiet));
            }
            if (highest != null) {
                state.put("version:" + kind, highest.toString());
                state.put("checked:" + kind, Long.toString(time));
            } else if (!kind.equals("hotfix")) {
                throw new JSONException("Could not establish the Engine " + kind + " baseline");
            }
        }
        state.put("success", Long.toString(time));
        state.put("error", "");
        db.batch(Settings.ENGINE, state, found);
    }

    private static List<Topic> scan(Sources.Fetch fetch, long cutoff) throws Exception {
        List<Topic> found = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        long previous = Long.MAX_VALUE;
        for (int page = 0; page < 100; page++) {
            JSONObject list = fetch.get(Sources.ENGINE_URL + "?order=created&ascending=false&page=" + page)
                    .getJSONObject("topic_list");
            JSONArray topics = list.getJSONArray("topics");
            Sources.need(list.has("more_topics_url"), "Engine pagination changed");
            long newest = Long.MIN_VALUE;
            for (int i = 0; i < topics.length(); i++) {
                JSONObject topic = topics.getJSONObject(i);
                long id = Sources.integer(topic, "id", 1, Long.MAX_VALUE);
                long date = Sources.date(topic.getString("created_at"));
                if (!topic.optBoolean("pinned")) {
                    Sources.need(date <= previous, "Engine announcements are out of order");
                    previous = date;
                    newest = Math.max(newest, date);
                }
                if (!visited.add(id)) continue;
                String title = topic.getString("title");
                Release release = classify(title);
                if (release != null) found.add(new Topic(release, title, id, date));
                else Sources.need(!UNRECOGNIZED.matcher(title).find(), "Unrecognized Engine announcement title");
            }
            if (Sources.text(list, "more_topics_url").isEmpty() || (newest != Long.MIN_VALUE && newest < cutoff)) {
                found.sort(Comparator.comparing(topic -> topic.release().version()));
                return found;
            }
            Sources.need(topics.length() > 0, "Incomplete Engine page");
        }
        throw new JSONException("Engine page limit reached");
    }
}
