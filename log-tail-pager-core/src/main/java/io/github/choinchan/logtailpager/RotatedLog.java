package io.github.choinchan.logtailpager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * {@code app.log}, {@code app.log.1}, {@code app.log.2.gz}, ... seen as one log, newest line first.
 *
 * <p>The file list is read again on every call, so a rotation shows up as a {@link LogChangedException}
 * when you come back with an old cursor, and also when it happens between two files of one call.
 * {@code .gz} files cannot be read from the end: the first time one
 * is needed it is unpacked into a temporary file, then read like any other. The copy is kept until the {@code .gz}
 * changes or {@link #close()}.
 *
 * <p>Logs through {@link System.Logger}, so there is still no dependency. File names, sizes and positions only:
 * never a line of the log or the search text.
 */
public final class RotatedLog implements AutoCloseable {

    private static final Logger LOG = System.getLogger(RotatedLog.class.getName());
    private static final Pattern ROTATED = Pattern.compile("\\.(\\d{1,4})(\\.gz)?"); // not dates like .20261224
    private static final int MAX_PAGE = 100_000;

    private final Path base;
    private final Options options;
    private final Map<Path, Unpacked> unpacked = new HashMap<>();
    private final List<Path> trash = new ArrayList<>();
    private int walking;
    private Path tempDir;

    public RotatedLog(Path base) {
        this(base, Options.defaults());
    }

    public RotatedLog(Path base, Options options) {
        this.base = base.toAbsolutePath().normalize();
        this.options = options;
    }

    /** Lines before {@code before} (null = from the newest line), at most {@code size} of them. */
    public Page page(Cursor before, int size) {
        if (size < 1 || size > MAX_PAGE) {
            throw new IllegalArgumentException("size must be 1.." + MAX_PAGE);
        }
        return logProblem("page", before, () -> readPage(before, size));
    }

    private Page readPage(Cursor before, int size) {
        try (Walk walk = new Walk(before)) {
            List<LogEntry> lines = new ArrayList<>();
            while (lines.size() < size && walk.hasNext()) {
                lines.add(walk.next());
            }
            return new Page(lines, lines.isEmpty() ? null : walk.cursorBefore(lines.get(lines.size() - 1)));
        }
    }

    /**
     * Looks for {@code query} from the newest line backwards.
     *
     * <p>Stops when {@code maxMatches} lines matched or {@code limit} has passed (checked after each line, so at
     * least one line is looked at per call). Pass {@link SearchResult#next()} back in to continue; the matches
     * of all the calls together are the same as one call without limits. A line cut by
     * {@link Options#maxLineBytes()} is searched only in its kept start.
     */
    public SearchResult search(String query, Cursor before, Duration limit, int maxMatches, boolean ignoreCase) {
        if (query == null || query.isEmpty()) {
            throw new IllegalArgumentException("query must not be empty");
        }
        if (maxMatches < 1) {
            throw new IllegalArgumentException("maxMatches must be at least 1");
        }
        return logProblem("search", before, () -> look(query, before, limit, maxMatches, ignoreCase));
    }

    private SearchResult look(String query, Cursor before, Duration limit, int maxMatches, boolean ignoreCase) {
        long deadline = options.nanoClock().getAsLong() + limit.toNanos();
        List<SearchResult.Match> matches = new ArrayList<>();
        long scanned = 0;
        try (Walk walk = new Walk(before)) {
            while (walk.hasNext()) {
                LogEntry entry = walk.next();
                scanned++;
                int at = Snippets.indexOf(entry.text(), query, ignoreCase);
                if (at >= 0) {
                    matches.add(new SearchResult.Match(entry, Snippets.around(entry.text(), at, query.length(), 40)));
                }
                boolean full = matches.size() >= maxMatches;
                boolean late = options.nanoClock().getAsLong() - deadline >= 0;
                if (full || late) {
                    return new SearchResult(matches, walk.cursorBefore(entry), scanned, late && !full);
                }
            }
        }
        return new SearchResult(matches, null, scanned, false);
    }

    private <T> T logProblem(String action, Cursor before, Supplier<T> call) {
        try {
            return call.get();
        } catch (LogChangedException e) {
            LOG.log(Level.INFO, () -> "log changed under a reader, cursor refused action=" + action + " log=" + base
                    + " reason=" + e.reason() + " detail=\"" + e.getMessage() + "\" cursor="
                    + (before == null ? "none" : "file " + before.file() + " byte " + before.before()));
            throw e;
        } catch (UncheckedIOException e) {
            // the operating system's text: a path and a reason, never log content
            LOG.log(Level.WARNING, "log read failed action=" + action + " log=" + base + " error="
                    + e.getCause().getClass().getName() + " detail=\"" + e.getCause().getMessage() + "\"");
            throw e;
        }
    }

    /** File names in reading order (newest first), as of now. */
    public List<String> files() {
        return sources().stream().map(Source::name).toList();
    }

    @Override
    public synchronized void close() {
        for (Unpacked u : unpacked.values()) {
            deleteQuietly(u.path());
        }
        unpacked.clear();
        trash.forEach(RotatedLog::deleteQuietly);
        trash.clear();
        if (tempDir != null) {
            if (!deleteQuietly(tempDir)) {
                LOG.log(Level.WARNING, "unpacked copies left on disk dir=" + tempDir + ": delete them by hand");
            }
            tempDir = null;
        }
    }

    // ------------------------------------------------------------------ files

    private record Source(String name, Path path, boolean gz) {
    }

    private record Unpacked(long size, long modified, Path path) {
    }

    private List<Source> sources() {
        List<Source> found = new ArrayList<>();
        if (Files.isRegularFile(base)) {
            found.add(new Source(base.getFileName().toString(), base, false));
        }
        Path dir = base.getParent();
        String prefix = base.getFileName().toString();
        Map<Integer, Source> numbered = new HashMap<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : (Iterable<Path>) stream::iterator) {
                String name = p.getFileName().toString();
                if (!name.startsWith(prefix) || !Files.isRegularFile(p)) {
                    continue;
                }
                Matcher m = ROTATED.matcher(name.substring(prefix.length()));
                if (!m.matches()) {
                    continue;
                }
                int n = Integer.parseInt(m.group(1));
                boolean gz = m.group(2) != null;
                Source old = numbered.get(n);
                if (old == null || old.gz() && !gz) {
                    numbered.put(n, new Source(name, p, gz));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        numbered.keySet().stream().sorted().forEach(n -> found.add(numbered.get(n)));
        return found;
    }

    /** A file we can seek in: the file itself, or the unpacked copy of a .gz. */
    private synchronized Path readable(Source source) {
        if (!source.gz()) {
            return source.path();
        }
        try {
            long size = Files.size(source.path());
            long modified = Files.getLastModifiedTime(source.path()).toMillis();
            Unpacked have = unpacked.get(source.path());
            if (have != null && have.size() == size && have.modified() == modified) {
                return have.path();
            }
            if (have != null) {
                trash.add(have.path());
            }
            if (tempDir == null) {
                tempDir = options.gzTempDir() != null
                        ? Files.createTempDirectory(options.gzTempDir(), "log-tail-pager")
                        : Files.createTempDirectory("log-tail-pager");
            }
            Path target = Files.createTempFile(tempDir, "unpacked", ".log");
            unpack(source.path(), target);
            unpacked.put(source.path(), new Unpacked(size, modified, target));
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void unpack(Path gz, Path target) throws IOException {
        long start = System.nanoTime();
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = new GZIPInputStream(Files.newInputStream(gz), 64 * 1024);
                OutputStream out = Files.newOutputStream(target)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > options.maxGzBytes()) {
                    throw new IllegalStateException(gz.getFileName() + " unpacks to more than maxGzBytes");
                }
                out.write(buf, 0, n);
            }
        } catch (RuntimeException | IOException e) {
            LOG.log(Level.WARNING, "unpack failed file=" + gz + " unpackedBytes=" + total + " limit="
                    + options.maxGzBytes() + " error=" + e.getClass().getName() + " detail=\"" + e.getMessage()
                    + "\": every call that reaches this file fails");
            Files.deleteIfExists(target);
            throw e;
        }
        // other calls on this log wait while a file is unpacked
        LOG.log(Level.INFO, "unpacked file=" + gz + " bytes=" + total + " tookMs="
                + (System.nanoTime() - start) / 1_000_000);
    }

    private synchronized void startWalking() {
        walking++;
    }

    /** Old unpacked copies may still be read by another call, so they go when the last one is done. */
    private synchronized void stopWalking() {
        walking--;
        if (walking == 0) {
            unpacked.entrySet().removeIf(e -> !Files.exists(e.getKey()) && trash.add(e.getValue().path()));
            trash.removeIf(RotatedLog::deleteQuietly);
        }
    }

    private static boolean deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
            return true;
        } catch (IOException e) {
            return false; // tried again after the next call
        }
    }

    // ------------------------------------------------------------------ walking

    /** All lines from a cursor on, newest first, moving to the next older file when one runs out. */
    private final class Walk implements Iterator<LogEntry>, AutoCloseable {
        private final List<Source> files = sources();
        private final Map<Integer, Path> plain = new HashMap<>();
        private int index;
        private BackwardLines current;
        private Cursor head; // what the current file looked like when it was opened
        private LogEntry peeked;

        Walk(Cursor from) {
            startWalking();
            try {
                startAt(from);
            } catch (RuntimeException e) {
                stopWalking();
                throw e;
            }
        }

        private void startAt(Cursor from) {
            if (from == null) {
                index = -1; // opened lazily at the end of file 0
                return;
            }
            if (from.file() >= files.size()) {
                throw new LogChangedException(LogChangedException.Reason.ROTATED, "the cursor's file is gone");
            }
            index = from.file();
            boolean fromEnd = from.before() == Cursor.END;
            from.verify(fromEnd ? files.get(index).path() : plainOf(index));
            open(index, fromEnd ? Cursor.size(plainOf(index)) : from.before());
        }

        private Path plainOf(int i) {
            return plain.computeIfAbsent(i, k -> readable(files.get(k)));
        }

        private void open(int i, long end) {
            index = i;
            head = Cursor.atEndOf(i, files.get(i).path());
            current = new BackwardLines(plainOf(i), end, options.blockSize(), options.maxLineBytes());
        }

        @Override
        public boolean hasNext() {
            if (peeked != null) {
                return true;
            }
            while (true) {
                if (current != null && current.hasNext()) {
                    LogLine line = current.next();
                    peeked = new LogEntry(index, files.get(index).name(), line.offset(), line.text(), line.truncated());
                    return true;
                }
                if (current != null) {
                    current.close();
                    current = null;
                }
                int nextIndex = index + 1;
                if (nextIndex >= files.size()) {
                    return false;
                }
                Cursor left = head;
                open(nextIndex, Cursor.size(plainOf(nextIndex)));
                if (left != null) {
                    // rotated since we opened the file we just finished? then "the next file" is that same file again
                    left.verify(files.get(left.file()).path());
                }
            }
        }

        @Override
        public LogEntry next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            LogEntry out = peeked;
            peeked = null;
            return out;
        }

        /** Where to continue after {@code last}: before it, or at the end of the next older file. */
        Cursor cursorBefore(LogEntry last) {
            int older = last.file() + 1;
            Cursor next;
            if (last.offset() > 0) {
                next = Cursor.at(last.file(), last.offset(), plainOf(last.file()));
            } else {
                next = older < files.size() ? Cursor.atEndOf(older, files.get(older).path()) : null;
            }
            // The checksum above was read by file name. If the log was rotated while this call was reading, that name
            // is another file by now and the cursor would fit the wrong one.
            if (next != null && head != null) {
                head.verify(files.get(head.file()).path());
            }
            return next;
        }

        @Override
        public void close() {
            if (current != null) {
                current.close();
            }
            stopWalking();
        }
    }
}
