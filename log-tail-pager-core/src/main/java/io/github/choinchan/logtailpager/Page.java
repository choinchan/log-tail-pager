package io.github.choinchan.logtailpager;

import java.util.List;

/**
 * @param lines newest first
 * @param next  pass to {@link RotatedLog#page} for the older lines; {@code null} when nothing older exists
 */
public record Page(List<LogEntry> lines, Cursor next) {
}
