package io.github.choinchan.logtailpager;

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32C;

/**
 * "Continue before this place." A byte position, not a page number, so lines appended to the
 * file while you page do not move it.
 *
 * <p>The cursor also remembers a checksum of the file's first bytes (at most 256, and never more than
 * the bytes before the position). Bytes before a position never change in an append-only log, so a
 * different checksum or a shorter file means the file was rotated or truncated. A cursor that points to the
 * end of an older file ({@link #END}) carries the checksum of that file as it lies on disk.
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
        // A cursor comes back from the outside (a URL). checkLength decides how much memory verify() takes,
        // so only the values this class itself writes are accepted.
        if (file < 0 || before < END || checkLength < 0 || checkLength > CHECK_BYTES
                || before != END && checkLength != Math.min(CHECK_BYTES, before)) {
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

    /** "From the end of this file." {@code storedFile} is the file on disk; a .gz does not have to be unpacked. */
    static Cursor atEndOf(int file, Path storedFile) {
        int length = (int) Math.min(CHECK_BYTES, size(storedFile));
        return new Cursor(file, END, length, checksum(storedFile, length));
    }

    /**
     * Throws {@link LogChangedException} when {@code path} is not the file this cursor was made for.
     * Pass what the cursor was made from: the stored file for {@link #END}, otherwise the plain text.
     */
    void verify(Path path) {
        if (before != END && size(path) < before) {
            throw new LogChangedException(LogChangedException.Reason.TRUNCATED,
                    "file is shorter than the cursor position");
        }
        if (checksum(path, checkLength) != checkHash) {
            throw new LogChangedException(LogChangedException.Reason.ROTATED,
                    "file starts differently than when the cursor was made");
        }
    }

    private static long checksum(Path path, int length) {
        if (length == 0) {
            return 0;
        }
        ByteBuffer buf = ByteBuffer.allocate(length);
        try (FileChannel f = FileChannel.open(path, StandardOpenOption.READ)) {
            readFully(f, buf, 0);
        } catch (EOFException e) {
            throw new LogChangedException(LogChangedException.Reason.TRUNCATED, "file got shorter while reading");
        } catch (NoSuchFileException e) {
            throw gone();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        CRC32C crc = new CRC32C();
        crc.update(buf.array(), 0, length);
        return crc.getValue();
    }

    static long size(Path path) {
        try {
            return Files.size(path);
        } catch (NoSuchFileException e) {
            throw gone();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Fills {@code buf} from byte {@code at} on. */
    static void readFully(FileChannel channel, ByteBuffer buf, long at) throws IOException {
        while (buf.hasRemaining()) {
            int n = channel.read(buf, at + buf.position());
            if (n < 0) {
                throw new EOFException();
            }
        }
    }

    static LogChangedException gone() {
        return new LogChangedException(LogChangedException.Reason.ROTATED, "a log file disappeared while reading");
    }
}
