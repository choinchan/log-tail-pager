package io.github.choinchan.logtailpager;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The plain way to read lines: from the start, on the whole text. The backwards reader must agree with it. */
final class Forward {

    private Forward() {
    }

    static List<String> lines(byte[] bytes) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '\n') {
                out.add(cut(bytes, start, i));
                start = i + 1;
            }
        }
        if (start < bytes.length) {
            out.add(cut(bytes, start, bytes.length));
        }
        return out;
    }

    /** Byte position where each line starts. */
    static List<Long> starts(byte[] bytes) {
        List<Long> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '\n') {
                out.add((long) start);
                start = i + 1;
            }
        }
        if (start < bytes.length) {
            out.add((long) start);
        }
        return out;
    }

    private static String cut(byte[] b, int from, int to) {
        if (to > from && b[to - 1] == '\r') {
            to--;
        }
        return new String(b, from, to - from, StandardCharsets.UTF_8);
    }
}
