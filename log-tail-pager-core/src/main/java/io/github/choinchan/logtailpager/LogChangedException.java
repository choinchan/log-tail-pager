package io.github.choinchan.logtailpager;

/** The file behind a cursor is no longer the file the cursor was made for. Start again from the newest page. */
public final class LogChangedException extends RuntimeException {

    public enum Reason {
        /** The file is now shorter than the cursor position. */
        TRUNCATED,
        /** The file is long enough but its first bytes differ, or the file list moved: rotation. */
        ROTATED
    }

    private final Reason reason;

    public LogChangedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
