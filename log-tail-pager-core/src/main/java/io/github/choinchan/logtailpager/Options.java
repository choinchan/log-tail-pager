package io.github.choinchan.logtailpager;

import java.nio.file.Path;
import java.util.function.LongSupplier;

/**
 * Tuning knobs. All fields have safe defaults; use the {@code with...} methods to change one.
 *
 * @param blockSize    bytes read per disk read when going backwards (at least 1)
 * @param maxLineBytes a line longer than this is cut to its first {@code maxLineBytes} bytes and flagged
 * @param gzTempDir    where unpacked {@code .gz} files are kept; {@code null} = a fresh temp directory
 * @param maxGzBytes   a {@code .gz} file that unpacks to more than this is refused
 * @param nanoClock    time source for search limits (replace in tests)
 */
public record Options(int blockSize, int maxLineBytes, Path gzTempDir, long maxGzBytes, LongSupplier nanoClock) {

    public Options {
        if (blockSize < 1) {
            throw new IllegalArgumentException("blockSize must be at least 1");
        }
        if (maxLineBytes < 4) {
            throw new IllegalArgumentException("maxLineBytes must be at least 4");
        }
        if (maxGzBytes < 0) {
            throw new IllegalArgumentException("maxGzBytes must not be negative");
        }
        if (nanoClock == null) {
            nanoClock = System::nanoTime;
        }
    }

    public static Options defaults() {
        return new Options(64 * 1024, 64 * 1024, null, 2L << 30, System::nanoTime);
    }

    public Options withBlockSize(int value) {
        return new Options(value, maxLineBytes, gzTempDir, maxGzBytes, nanoClock);
    }

    public Options withMaxLineBytes(int value) {
        return new Options(blockSize, value, gzTempDir, maxGzBytes, nanoClock);
    }

    public Options withGzTempDir(Path value) {
        return new Options(blockSize, maxLineBytes, value, maxGzBytes, nanoClock);
    }

    public Options withMaxGzBytes(long value) {
        return new Options(blockSize, maxLineBytes, gzTempDir, value, nanoClock);
    }

    public Options withNanoClock(LongSupplier value) {
        return new Options(blockSize, maxLineBytes, gzTempDir, maxGzBytes, value);
    }
}
