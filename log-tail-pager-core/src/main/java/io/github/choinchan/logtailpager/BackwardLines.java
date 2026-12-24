package io.github.choinchan.logtailpager;

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Lines of one file, newest (last) first, read in blocks from {@code end} towards the start.
 *
 * <p>Lines follow the usual rules: LF or CRLF ends a line, a last line without a line break counts,
 * and a file that ends with a line break has no extra empty line after it. Only the bytes before
 * {@code end} are read, so a file that grows while you read does not disturb the result.
 *
 * <p>Line breaks are found on bytes. The byte 0x0A never occurs inside a multi-byte UTF-8 character,
 * so a character that straddles a block boundary is never split: text is decoded only after the whole
 * line has been collected.
 *
 * <p>The file is opened through {@link FileChannel}, which on Windows still lets the logger rename or delete
 * it while we read ({@code RandomAccessFile} would block the rotation).
 */
public final class BackwardLines implements Iterator<LogLine>, AutoCloseable {

    private final FileChannel file;
    private final int blockSize;
    private final int maxLineBytes;
    private long pos;
    private final ArrayDeque<byte[]> parts = new ArrayDeque<>();
    private long partsLength;
    private boolean overflow;
    private boolean atEnd = true;
    private boolean finished;
    private final ArrayDeque<LogLine> ready = new ArrayDeque<>();

    public BackwardLines(Path path, long end, int blockSize, int maxLineBytes) {
        if (end < 0 || blockSize < 1 || maxLineBytes < 4) {
            throw new IllegalArgumentException("bad end/blockSize/maxLineBytes");
        }
        this.blockSize = blockSize;
        this.maxLineBytes = maxLineBytes;
        try {
            this.file = FileChannel.open(path, StandardOpenOption.READ);
            if (file.size() < end) {
                file.close();
                throw new LogChangedException(LogChangedException.Reason.TRUNCATED,
                        "file is shorter than the cursor position");
            }
        } catch (NoSuchFileException e) {
            throw Cursor.gone();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        this.pos = end;
        this.finished = end == 0;
    }

    @Override
    public boolean hasNext() {
        while (ready.isEmpty() && !finished) {
            readBlock();
        }
        return !ready.isEmpty();
    }

    @Override
    public LogLine next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        return ready.removeFirst();
    }

    @Override
    public void close() {
        try {
            file.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void readBlock() {
        int n = (int) Math.min(blockSize, pos);
        pos -= n;
        byte[] buf = new byte[n];
        try {
            Cursor.readFully(file, ByteBuffer.wrap(buf), pos);
        } catch (EOFException e) {
            throw new LogChangedException(LogChangedException.Reason.TRUNCATED, "file got shorter while reading");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int segmentEnd = n;
        for (int i = n - 1; i >= 0; i--) {
            if (buf[i] == '\n') {
                addPart(buf, i + 1, segmentEnd);
                closeLine(pos + i + 1);
                segmentEnd = i;
            }
        }
        addPart(buf, 0, segmentEnd);
        if (pos == 0) {
            closeLine(0);
            finished = true;
        }
    }

    private void addPart(byte[] buf, int from, int to) {
        int length = to - from;
        if (length == 0) {
            return;
        }
        partsLength += length;
        if (overflow) {
            return;
        }
        if (partsLength > maxLineBytes) {
            overflow = true;
            parts.clear();
            return;
        }
        byte[] copy = new byte[length];
        System.arraycopy(buf, from, copy, 0, length);
        parts.addFirst(copy);
    }

    private void closeLine(long start) {
        boolean skip = atEnd && partsLength == 0;
        atEnd = false;
        if (!skip) {
            ready.addLast(overflow ? longLine(start) : shortLine(start));
        }
        parts.clear();
        partsLength = 0;
        overflow = false;
    }

    private LogLine shortLine(long start) {
        byte[] all = new byte[(int) partsLength];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, all, at, part.length);
            at += part.length;
        }
        int length = all.length;
        if (length > 0 && all[length - 1] == '\r') {
            length--;
        }
        return new LogLine(start, new String(all, 0, length, StandardCharsets.UTF_8), false);
    }

    /** Too long to keep: read only its beginning again from the file. */
    private LogLine longLine(long start) {
        try {
            byte[] head = new byte[maxLineBytes + 3];
            ByteBuffer into = ByteBuffer.wrap(head);
            while (into.hasRemaining() && file.read(into, start + into.position()) >= 0) {
                // keep filling until the buffer is full or the file ends
            }
            int got = into.position();
            int cut = Math.min(maxLineBytes, got);
            while (cut > 0 && cut < got && (head[cut] & 0xC0) == 0x80) {
                cut--;
            }
            return new LogLine(start, new String(head, 0, cut, StandardCharsets.UTF_8), true);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
