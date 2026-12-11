package com.fabwatch.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Compatibility {
    static final String VERSIONS = "compatibility:versions:";
    static final String MUTE = "compatibility:mute:";
    static final String HIDDEN = "compatibility:hidden";
    static final String NOTICE = "compatibility:notice:";
    static final String PRESENTED = "compatibility:presented:";
    static final String NOT_UNREAL = "not-unreal";
    static final String NO_SHARED_VERSION = "no-shared-version";
    private static final Pattern FAB_VERSION = Pattern.compile("UE_(\\d{1,3})\\.(\\d{1,3})(?:\\.\\d{1,3})?");

    record Product(String id, String title, String versions) {}

    static boolean hasUnreal(JSONArray formats) throws JSONException {
        for (int i = 0; i < formats.length(); i++) {
            if ("unreal-engine".equals(formats.getJSONObject(i).getJSONObject("assetFormatType").getString("code")))
                return true;
        }
        return false;
    }

    static String bundleVersions(JSONArray members, Set<String> catalog, Map<String, String> snapshots)
            throws JSONException {
        if (members == null || members.length() == 0) return "";
        Set<String> shared = null;
        for (int i = 0; i < members.length(); i++) {
            String member = members.getString(i);
            if (!catalog.contains(member)) return "";
            String versions = snapshots.getOrDefault(VERSIONS + member, "");
            if (versions.isEmpty() || NO_SHARED_VERSION.equals(versions)) return "";
            if (NOT_UNREAL.equals(versions)) continue;
            if (shared == null) shared = new HashSet<>(List.of(versions.split(", ")));
            else shared.retainAll(List.of(versions.split(", ")));
        }
        if (shared == null) return NOT_UNREAL;
        if (shared.isEmpty()) return NO_SHARED_VERSION;
        List<String> ordered = new ArrayList<>(shared);
        ordered.sort(Comparator.comparing(version -> EngineSource.Version.parse(version + ".0")));
        return String.join(", ", ordered);
    }

    static String displayVersions(String versions) {
        if (NO_SHARED_VERSION.equals(versions)) return "No shared version for this bundle";
        if (versions.isEmpty() || NOT_UNREAL.equals(versions)) return "";
        TreeSet<EngineSource.Version> sorted = new TreeSet<>();
        for (String version : versions.split(", ")) sorted.add(EngineSource.Version.parse(version + ".0"));
        List<String> ranges = new ArrayList<>();
        EngineSource.Version previous = null;
        String start = "";
        for (EngineSource.Version version : sorted) {
            String label = version.major() + "." + version.minor();
            if (previous != null && version.major() == previous.major() && version.minor() == previous.minor() + 1) {
                ranges.set(ranges.size() - 1, start + " ... " + label);
            } else {
                start = label;
                ranges.add(label);
            }
            previous = version;
        }
        return "Listed UE versions  " + String.join(", ", ranges);
    }

    static String declaredVersions(JSONObject response) throws JSONException {
        Sources.need("unreal-engine".equals(response.getJSONObject("assetFormatType").getString("code")),
                "Unexpected compatibility format");
        JSONArray entries = response.getJSONArray("versions");
        TreeSet<Integer> versions = new TreeSet<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONArray raw = entries.getJSONObject(i).getJSONArray("engineVersions");
            Sources.need(raw.length() > 0, "Missing declared Unreal Engine versions");
            for (int j = 0; j < raw.length(); j++) {
                Matcher version = FAB_VERSION.matcher(raw.getString(j));
                if (!version.matches()) throw new JSONException("Unrecognized Unreal Engine version");
                versions.add(1000 * Integer.parseInt(version.group(1)) + Integer.parseInt(version.group(2)));
            }
        }
        List<String> normalized = new ArrayList<>(versions.size());
        for (int version : versions) normalized.add((version / 1000) + "." + (version % 1000));
        return String.join(", ", normalized);
    }

    static String release(WatchStore db) {
        String value = db.meta(Settings.ENGINE, "version:release", "");
        if (value.isEmpty()) return "";
        EngineSource.Version version = EngineSource.Version.parse(value);
        return version.major() + "." + version.minor();
    }

    static List<Product> missing(WatchStore db, Settings prefs, String version) {
        if (!prefs.compatibility() || prefs.seller().isEmpty() || version.isEmpty()) return List.of();
        String scope = prefs.sellerScope();
        Map<String, String> data = db.compatibility(scope);
        if (version.equals(data.get(HIDDEN))) return List.of();
        List<Product> missing = new ArrayList<>();
        try {
            JSONArray items = new JSONArray(db.meta(scope, "catalog", "[]"));
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String id = item.getString("id");
                String mute = data.get(MUTE + id);
                String versions = data.getOrDefault(VERSIONS + id, "");
                if (versions.isEmpty() || NOT_UNREAL.equals(versions) || List.of(versions.split(", ")).contains(version)
                        || "all".equals(mute) || version.equals(mute)) continue;
                missing.add(new Product(id, item.getString("title"), versions));
            }
        } catch (JSONException error) {
            return List.of();
        }
        missing.sort(Comparator.comparing(Product::title, String.CASE_INSENSITIVE_ORDER).thenComparing(Product::id));
        return missing;
    }
}
