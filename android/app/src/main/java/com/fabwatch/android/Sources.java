package com.fabwatch.android;

import android.net.Uri;
import android.text.Html;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class Sources {
    static final String FAB = "https://www.fab.com";
    static final String FORUM = "https://forums.unrealengine.com";
    static final String ENGINE_URL = FORUM + "/c/general/announcements/49.json";
    interface Fetch { JSONObject get(String url) throws Exception; }
    record Seller(String id, String name) {}
    record Product(String id, String title, String path) {
        String url() { return FAB + "/" + path + "/" + id; }
    }
    record Listing(int ratings, boolean discussion, JSONObject data) {}
    record ForumBatch(List<Event> events, JSONObject checkpoint) {}

    private final Fetch fetch;
    Sources(Fetch fetch) { this.fetch = fetch; }

    static String sellerFromUrl(String value) {
        String input = value.trim();
        if (!input.contains("://")) input = "https://" + input;
        URI uri;
        try {
            uri = URI.create(input);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Enter a valid Fab seller link.");
        }
        String host = uri.getHost();
        String path = uri.getRawPath();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                || !("fab.com".equalsIgnoreCase(host) || "www.fab.com".equalsIgnoreCase(host))
                || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443) || path == null) {
            throw new IllegalArgumentException("Enter a Fab seller link, such as fab.com/sellers/YourName.");
        }
        String[] segments = path.replaceFirst("/+$", "").split("/", -1);
        if (segments.length < 3 || segments.length > 4 || !"sellers".equals(segments[1])
                || (segments.length == 4 && !Set.of("listings", "about").contains(segments[3]))) {
            throw new IllegalArgumentException("Enter a Fab seller link, such as fab.com/sellers/YourName.");
        }
        String name = Uri.decode(segments[2]).trim();
        if (name.isEmpty() || name.length() > 150
                || name.chars().anyMatch(c -> c < 32 || "/\\?#".indexOf(c) >= 0)) {
            throw new IllegalArgumentException("The seller name in this link is invalid.");
        }
        return name;
    }

    Seller resolve(String name) throws Exception {
        JSONObject result = fetch.get(FAB + "/i/sellers/name/" + HttpJson.segment(name));
        String id = text(result, "sellerId");
        String actual = text(result, "sellerName");
        need(result.optBoolean("isSeller") && !id.isBlank() && !actual.isBlank(), "Fab seller not found");
        return new Seller(id, actual);
    }

    List<Product> catalog(String name) throws Exception {
        String url = FAB + "/i/listings/search?seller=" + HttpJson.segment(name) + "&sort_by=listingTypeWeight";
        Set<String> pages = new HashSet<>();
        Map<String, Product> products = new LinkedHashMap<>();
        while (!url.isEmpty()) {
            URI uri = URI.create(url);
            need(HttpJson.safeSource(url) && "www.fab.com".equals(uri.getHost())
                    && "/i/listings/search".equals(uri.getPath()), "Unexpected catalog page");
            need(pages.size() < 100 && pages.add(url), "Catalog pagination did not advance");
            JSONObject root = fetch.get(url);
            JSONArray items = root.getJSONArray("results");
            need(root.has("next"), "Catalog pagination missing");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String id = item.getString("uid");
                need(UUID.fromString(id).toString().equals(id) && !products.containsKey(id), "Invalid catalog item");
                String listingType = item.getString("listingType");
                products.put(id, new Product(id, item.getString("title"),
                        "bundle".equals(listingType) ? "bundles" : "listings"));
            }
            String next = text(root, "next");
            url = next.isEmpty() ? "" : uri.resolve(next).toString();
        }
        return List.copyOf(products.values());
    }

    Listing listing(Product product) throws Exception {
        JSONObject result = fetch.get(FAB + "/i/" + product.path() + "/" + product.id());
        String discussion = text(result, "commentThreadStatus");
        need(product.id().equals(result.getString("uid")) && result.has("commentThreadStatus")
                && (discussion.isEmpty() || "active".equals(discussion)), "Unexpected listing details");
        return new Listing((int) integer(result, "total", 0, Integer.MAX_VALUE, "ratings"),
                "active".equals(discussion), result);
    }

    String compatibility(Product product, Listing details) throws Exception {
        if (details == null) return "";
        JSONArray formats = details.data().optJSONArray("assetFormats");
        if (formats == null) return "";
        if (!Compatibility.hasUnreal(formats)) return Compatibility.NOT_UNREAL;
        return Compatibility.declaredVersions(fetch.get(FAB + "/i/" + product.path() + "/"
                + product.id() + "/asset-formats/unreal-engine"));
    }

    long topic(Product product) throws Exception {
        JSONObject result = fetch.get(FAB + "/i/listings/" + product.id() + "/comment-thread");
        return integer(result, "threadId", 1, Long.MAX_VALUE);
    }

    List<Event> reviews(String scope, Product product, long since) throws Exception {
        int offset = 0, total = -1;
        Map<String, Event> result = new LinkedHashMap<>();
        for (int page = 0; page < 1000; page++) {
            JSONObject data = fetch.get(FAB + "/i/store/listings/" + product.id() + "/reviews?start=" + offset);
            JSONArray records = data.getJSONArray("elements");
            JSONObject paging = data.getJSONObject("paging");
            int nowTotal = (int) integer(paging, "total", 0, Integer.MAX_VALUE);
            int count = (int) integer(paging, "count", 0, Integer.MAX_VALUE);
            need(integer(paging, "start", 0, Integer.MAX_VALUE) == offset
                    && (total == -1 || total == nowTotal), "Review pagination changed while checking");
            total = nowTotal;
            for (int i = 0; i < records.length(); i++) {
                JSONObject row = records.getJSONObject(i);
                String id = row.getString("uid");
                need(!id.isBlank() && !result.containsKey(id)
                        && product.id().equals(row.getString("targetId")), "Invalid review");
                String author = text(row, "authorEpicId"), owner = text(row, "targetOwner");
                long stamp = date(row.getString("createdAt"));
                String details = join(text(row, "authorDisplayName"), text(row, "title"), text(row, "content"));
                result.put(id, new Event(scope, "review:" + product.id() + ":" + id, "review",
                        product.title(), details, product.url(), stamp, row.optInt("rating", 0),
                        stamp <= since || (!author.isEmpty() && author.equals(owner))));
            }
            if (result.size() == total) return List.copyOf(result.values());
            need(result.size() < total && records.length() > 0 && count > 0
                    && offset <= Integer.MAX_VALUE - count, "Incomplete review list");
            offset += count;
        }
        throw new JSONException("Review pagination limit reached");
    }

    ForumBatch discussion(String scope, Product product, long topicId, JSONObject before, long since)
            throws Exception {
        String topicUrl = FORUM + "/t/" + topicId;
        JSONObject root = fetch.get(topicUrl + ".json");
        need(integer(root, "id", 1, Long.MAX_VALUE) == topicId, "Wrong discussion topic");
        JSONObject postStream = root.getJSONObject("post_stream");
        JSONArray stream = postStream.getJSONArray("stream");
        Set<Long> known = new HashSet<>();
        JSONArray saved = before.optJSONArray("seen");
        if (saved != null) for (int i = 0; i < saved.length(); i++) known.add(saved.getLong(i));
        Set<Long> current = new HashSet<>();
        Set<Long> needed = new HashSet<>();
        for (int i = 0; i < stream.length(); i++) {
            Object raw = stream.get(i);
            need(raw instanceof Number && ((Number) raw).longValue() > 0
                    && ((Number) raw).doubleValue() == ((Number) raw).longValue(), "Invalid discussion post ID");
            long id = ((Number) raw).longValue();
            need(current.add(id), "Repeated discussion post");
            if (!known.contains(id)) needed.add(id);
        }
        need(current.size() == integer(root, "posts_count", 0, Integer.MAX_VALUE), "Incomplete discussion list");
        Map<Long, JSONObject> posts = new LinkedHashMap<>();
        JSONArray firstPage = postStream.getJSONArray("posts");
        String ownerId = text(before, "ownerId"), ownerName = text(before, "ownerName");
        for (int i = 0; i < firstPage.length(); i++) {
            JSONObject post = firstPage.getJSONObject(i);
            if (integer(post, "post_number", 1, Integer.MAX_VALUE) == 1) {
                ownerId = text(post, "user_id");
                ownerName = text(post, "username");
            }
        }
        addPosts(firstPage, needed, posts);
        List<Long> missing = needed.stream().filter(id -> !posts.containsKey(id)).sorted().collect(
                java.util.stream.Collectors.toList());
        for (int start = 0; start < missing.size(); start += 20) {
            List<String> query = new ArrayList<>();
            for (long id : missing.subList(start, Math.min(start + 20, missing.size()))) {
                query.add("post_ids%5B%5D=" + id);
            }
            JSONObject page = fetch.get(topicUrl + "/posts.json?" + String.join("&", query));
            addPosts(page.getJSONObject("post_stream").getJSONArray("posts"), needed, posts);
        }
        need(posts.keySet().equals(needed), "Could not retrieve all new discussion posts");
        List<Event> events = new ArrayList<>();
        for (Map.Entry<Long, JSONObject> pair : posts.entrySet()) {
            JSONObject post = pair.getValue();
            long number = integer(post, "post_number", 1, Integer.MAX_VALUE);
            if (number == 1) continue;
            long stamp = date(post.getString("created_at"));
            String author = post.getString("username"), authorId = text(post, "user_id");
            boolean own = !ownerId.isEmpty() && !authorId.isEmpty()
                    ? ownerId.equals(authorId) : !ownerName.isEmpty() && ownerName.equalsIgnoreCase(author);
            String body = Html.fromHtml(post.getString("cooked"), Html.FROM_HTML_MODE_LEGACY).toString().trim();
            events.add(new Event(scope, "post:" + topicId + ":" + pair.getKey(), "comment", product.title(),
                    join(author, body), topicUrl + "/" + number, stamp, 0, own || stamp <= since, own, 0, 0));
        }
        known.addAll(current);
        return new ForumBatch(events, new JSONObject().put("seen", new JSONArray(known))
                .put("ownerId", ownerId).put("ownerName", ownerName));
    }

    private static void addPosts(JSONArray list, Set<Long> needed, Map<Long, JSONObject> result) throws JSONException {
        for (int i = 0; i < list.length(); i++) {
            JSONObject post = list.getJSONObject(i);
            long id = integer(post, "id", 1, Long.MAX_VALUE);
            if (needed.contains(id)) result.putIfAbsent(id, post);
        }
    }

    static String join(String... parts) {
        List<String> lines = new ArrayList<>();
        for (String part : parts) if (!part.isBlank()) lines.add(part);
        return String.join("\n", lines);
    }

    static long date(String value) { return Instant.parse(value).toEpochMilli(); }

    static String text(JSONObject object, String key) { return object.isNull(key) ? "" : object.optString(key, ""); }

    static long integer(JSONObject object, String key, long min, long max, String... parents) throws JSONException {
        for (String parent : parents) object = object.getJSONObject(parent);
        Object raw = object.get(key);
        if (raw instanceof Number) {
            Number number = (Number) raw;
            long value = number.longValue();
            if (number.doubleValue() == value && value >= min && value <= max) return value;
        }
        throw new JSONException("Invalid numeric field: " + key);
    }

    static void need(boolean condition, String message) throws JSONException {
        if (!condition) throw new JSONException(message);
    }
}
