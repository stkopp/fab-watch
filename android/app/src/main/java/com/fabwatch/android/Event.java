package com.fabwatch.android;

record Event(String scope, String key, String kind, String title, String details,
             String url, long created, int rating, boolean quiet, boolean own, long available, long expires) {
    Event(String scope, String key, String kind, String title, String details, String url,
          long created, int rating, boolean quiet) {
        this(scope, key, kind, title, details, url, created, rating, quiet, false, 0, 0);
    }

    boolean scheduled(long now) { return available > now; }

    String caption() {
        return switch (kind) {
            case "review" -> "Review";
            case "comment" -> "Discussion";
            case "rating" -> "Rating change";
            case "release" -> "Engine release";
            case "preview" -> "Engine preview";
            case "hotfix" -> "Engine hotfix";
            default -> "Activity";
        };
    }

    String ratingText() {
        if (rating < 1 || rating > 5) return "";
        return rating + "/5  " + "★★★★★".substring(0, rating) + "☆☆☆☆☆".substring(rating);
    }
}
