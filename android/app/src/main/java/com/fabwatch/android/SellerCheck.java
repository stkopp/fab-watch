package com.fabwatch.android;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SellerCheck {
    static void check(WatchStore db, Sources sources, String seller, long now, boolean compatibility) throws Exception {
        String scope = Settings.sellerScope(seller);
        long since = db.time(scope, "since");
        if (since == 0) {
            since = now;
            db.save(scope, "since", Long.toString(since));
        }
        Sources.Seller profile = sources.resolve(seller);
        List<Sources.Product> products;
        List<String> errors = new ArrayList<>();
        try {
            products = sources.catalog(profile.name());
            JSONArray saved = new JSONArray();
            for (Sources.Product product : products) {
                saved.put(new JSONObject().put("id", product.id()).put("title", product.title())
                        .put("path", product.path()).put("url", product.url()));
            }
            db.batch(scope, Map.of("catalog", saved.toString(), "sellerName", profile.name()), List.of());
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception catalogFailure) {
            errors.add("Catalog: " + describe(catalogFailure));
            products = readCatalog(db.meta(scope, "catalog", "[]"));
        }

        Map<String, JSONArray> bundles = new LinkedHashMap<>();
        Set<String> catalogIds = new HashSet<>();
        for (Sources.Product product : products) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String id = product.id();
            Sources.Listing details = null;
            try {
                details = sources.listing(product);
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception error) {
                errors.add("Listing: " + describe(error));
            }
            try {
                List<Event> reviews = new ArrayList<>(sources.reviews(scope, product, since));
                if (details != null) {
                    String key = "ratings:" + id;
                    long prior = db.time(scope, key);
                    long oldCheck = db.time(scope, "reviews:" + id);
                    long newReviews = reviews.stream().filter(review ->
                            !db.seen(scope, review.key())).count();
                    long delta = details.ratings() - prior - newReviews;
                    if (oldCheck > 0 && !db.meta(scope, key, "").isEmpty() && delta > 0) {
                        reviews.add(new Event(scope, "rating:" + id + ":" + oldCheck, "rating",
                                product.title(), delta + (delta == 1 ? " new rating" : " new ratings"),
                                product.url(), now, 0, false));
                    }
                    db.batch(scope, Map.of(key, Integer.toString(details.ratings()),
                            "reviews:" + id, Long.toString(now)), reviews);
                } else {
                    db.batch(scope, Map.of(), reviews);
                }
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception error) {
                errors.add("Reviews: " + describe(error));
            }
            long topic = db.time(scope, "topic:" + id);
            try {
                if (details != null && details.discussion()) {
                    topic = sources.topic(product);
                    db.save(scope, "topic:" + id, Long.toString(topic));
                }
                if (topic > 0 && (details == null || details.discussion())) {
                    String key = "forum:" + topic;
                    Sources.ForumBatch batch = sources.discussion(scope, product, topic,
                            new JSONObject(db.meta(scope, key, "{}")), since);
                    db.batch(scope, Map.of(key, batch.checkpoint().toString()), batch.events());
                }
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception error) {
                errors.add("Discussion: " + describe(error));
            }
            if (compatibility) {
                catalogIds.add(id);
                if ("bundles".equals(product.path())) {
                    bundles.put(id, details == null ? null : details.data().optJSONArray("bundledListings"));
                    continue;
                }
                String versions = "";
                try {
                    versions = sources.compatibility(product, details);
                } catch (InterruptedException cancelled) {
                    throw cancelled;
                } catch (Exception error) {
                    errors.add("UE compatibility: " + describe(error));
                }
                String key = Compatibility.VERSIONS + id;
                if (!versions.equals(db.meta(scope, key, ""))) db.save(scope, key, versions);
            }
        }
        if (!bundles.isEmpty()) {
            Map<String, String> saved = db.compatibility(scope);
            for (Map.Entry<String, JSONArray> bundle : bundles.entrySet()) {
                String versions = "";
                try {
                    versions = Compatibility.bundleVersions(bundle.getValue(), catalogIds, saved);
                } catch (org.json.JSONException error) {
                    errors.add("UE compatibility: " + describe(error));
                }
                String key = Compatibility.VERSIONS + bundle.getKey();
                if (!versions.equals(saved.getOrDefault(key, ""))) db.save(scope, key, versions);
            }
        }
        if (!errors.isEmpty()) throw new PartialCheck(errors.get(0)
                + (errors.size() > 1 ? " (" + errors.size() + " checks affected)" : ""));
        db.batch(scope, Map.of("success", Long.toString(now), "error", ""), List.of());
    }

    private static List<Sources.Product> readCatalog(String value) throws Exception {
        JSONArray saved = new JSONArray(value);
        List<Sources.Product> result = new ArrayList<>();
        for (int i = 0; i < saved.length(); i++) {
            JSONObject item = saved.getJSONObject(i);
            result.add(new Sources.Product(item.getString("id"), item.getString("title"), item.getString("path")));
        }
        return result;
    }

    static String describe(Exception error) {
        if (error instanceof HttpJson.Failure || error instanceof PartialCheck) return error.getMessage();
        if (error instanceof java.net.UnknownHostException || error instanceof java.net.SocketException
                || error instanceof java.net.SocketTimeoutException) return "No connection to the source";
        if (error.getMessage() == null || error instanceof org.json.JSONException
                || error instanceof IllegalArgumentException) return "The source returned unexpected data";
        return error instanceof IOException ? "Check could not finish" : "Check failed";
    }

    private static final class PartialCheck extends IOException {
        PartialCheck(String summary) { super(summary); }
    }
}
