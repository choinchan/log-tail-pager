package io.github.choinchan.logtailpager;

/**
 * One line of one file.
 *
 * @param offset    byte position where the line starts in the file (the file's own, unpacked bytes for {@code .gz})
 * @param text      the line without its line break; CRLF and LF are both removed
 * @param truncated true when the line was longer than {@link Options#maxLineBytes()} and {@code text} is only its start
 */
public record LogLine(long offset, String text, boolean truncated) {
}
