package io.github.choinchan.logtailpager;

import java.util.List;

/**
 * @param matches      newest first
 * @param next         where to continue; {@code null} when the whole log has been looked at
 * @param linesScanned how many lines this call looked at (so "nothing found" is not "nothing looked at")
 * @param timedOut     true when the call stopped because the time limit ran out
 */
public record SearchResult(List<Match> matches, Cursor next, long linesScanned, boolean timedOut) {

    /** @param snippet the matching text with a little before and after it */
    public record Match(LogEntry entry, String snippet) {
    }
}
