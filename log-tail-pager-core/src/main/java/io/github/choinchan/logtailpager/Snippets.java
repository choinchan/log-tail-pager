package io.github.choinchan.logtailpager;

final class Snippets {

    private Snippets() {
    }

    /** Index of {@code query} in {@code text}, or -1. Case-insensitive search keeps indexes of the original text. */
    static int indexOf(String text, String query, boolean ignoreCase) {
        if (!ignoreCase) {
            return text.indexOf(query);
        }
        int last = text.length() - query.length();
        for (int i = 0; i <= last; i++) {
            if (text.regionMatches(true, i, query, 0, query.length())) {
                return i;
            }
        }
        return -1;
    }

    /** The match with up to {@code around} chars on each side, "..." where cut. Never splits a surrogate pair. */
    static String around(String text, int index, int length, int around) {
        int from = Math.max(0, index - around);
        int to = Math.min(text.length(), index + length + around);
        if (from > 0 && from < text.length() && Character.isLowSurrogate(text.charAt(from))) {
            from--;
        }
        if (to < text.length() && to > 0 && Character.isHighSurrogate(text.charAt(to - 1))) {
            to++;
        }
        return (from > 0 ? "..." : "") + text.substring(from, to) + (to < text.length() ? "..." : "");
    }
}
