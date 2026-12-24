package io.github.choinchan.logtailpager;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.zip.CRC32C;

/**
 * "Continue before this place." A byte position, not a page number, so lines appended to the
 * file while you page do not move it.
 *
 * <p>The cursor also remembers a checksum of the file's first bytes (at most 256, and never more than
 * the bytes before the position). Bytes before a position never change in an append-only log, so a
 * different checksum or a shorter file means the file was rotated or truncated.
 *
 * @param file        0 = newest file ({@code app.log}), 1 = {@code app.log.1}, ...
 * @param before      lines that start before this byte are the next ones; {@link #END} = from the end of {@code file}
 * @param checkLength how many leading bytes the checksum covers
 * @param checkHash   CRC32C of those bytes
 */
public record Cursor(int file, long before, int checkLength, long checkHash) {

    public static final long END = -1;
    static final int CHECK_BYTES = 256;

    public Cursor {
        if (file < 0 || before < END || checkLength < 0) {
            throw new IllegalArgumentException("bad cursor");
        }
    }

    /** Short text safe for a URL, e.g. {@code 0.5231.256.9ac1f0d2}. */
    public String encode() {
        return file + "." + before + "." + checkLength + "." + Long.toHexString(checkHash);
    }

    public static Cursor parse(String text) {
        try {
            String[] p = text.split("\\.", -1);
            if (p.length != 4) {
                throw new IllegalArgumentException("bad cursor");
            }
            return new Cursor(Integer.parseInt(p[0]), Long.parseLong(p[1]), Integer.parseInt(p[2]),
                    Long.parseLong(p[3], 16));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad cursor", e);
        }
    }

    static Cursor at(int file, long before, Path plainFile) {
        int length = (int) Math.min(CHECK_BYTES, before);
        return new Cursor(file, before, length, checksum(plainFile, length));
    }

    /** Throws {@link LogChangedException} when {@code plainFile} is not the file this cursor was made for. */
    void verify(Path plainFile) {
        if (before == END) {
            return;
        }
        long length;
        try {
            length = java.nio.file.Files.size(plainFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (length < before) {
            throw new LogChangedException(LogChangedException.Reason.TRUNCATED,
                    "file is shorter than the cursor position");
        }
        if (checksum(plainFile, checkLength) != checkHash) {
            throw new LogChangedException(LogChangedException.Reason.ROTATED,
                    "file starts differently than when the cursor was made");
        }
    }

    private static long checksum(Path path, int length) {
        if (length == 0) {
            return 0;
        }
        byte[] buf = new byte[length];
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "r")) {
            f.readFully(buf);
        } catch (java.io.EOFException e) {
            throw new LogChangedException(LogChangedException.Reason.TRUNCATED, "file got shorter while reading");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        CRC32C crc = new CRC32C();
        crc.update(buf, 0, length);
        return crc.getValue();
    }
}
