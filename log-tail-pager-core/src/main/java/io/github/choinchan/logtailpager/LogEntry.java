package io.github.choinchan.logtailpager;

/**
 * A line together with where it came from.
 *
 * @param file      0 = newest file, 1 = the next older one, ...
 * @param fileName  file name such as {@code app.log.1.gz}
 * @param offset    byte position of the line inside that file
 */
public record LogEntry(int file, String fileName, long offset, String text, boolean truncated) {
}
