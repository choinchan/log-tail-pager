package io.github.choinchan.logtailpager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RotatedLogTest {

    @TempDir
    Path dir;

    static String text(String tag, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            sb.append(tag).append(' ').append(String.format("%04d", i)).append(" 로그 \uD83D\uDE00\n");
        }
        return sb.toString();
    }

    static List<String> expectedNewestFirst(String content) {
        List<String> lines = new ArrayList<>(Forward.lines(content.getBytes(StandardCharsets.UTF_8)));
        Collections.reverse(lines);
        return lines;
    }

    private List<String> readAll(RotatedLog log, int size) {
        List<String> out = new ArrayList<>();
        Cursor cursor = null;
        int guard = 0;
        do {
            Page page = log.page(cursor, size);
            page.lines().forEach(l -> out.add(l.text()));
            cursor = page.next();
            assertThat(guard++).isLessThan(100_000);
        } while (cursor != null);
        return out;
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7, 64, 4096})
    void pagingEverythingEqualsReadingForwardAndReversing(int block) throws IOException {
        String content = text("app", 0, 120);
        Path log = Files.writeString(dir.resolve("app.log"), content);
        try (RotatedLog rotated = new RotatedLog(log, Options.defaults().withBlockSize(block))) {
            assertThat(readAll(rotated, 1)).isEqualTo(expectedNewestFirst(content));
            assertThat(readAll(rotated, 13)).isEqualTo(expectedNewestFirst(content));
            assertThat(readAll(rotated, 500)).isEqualTo(expectedNewestFirst(content));
        }
    }

    @Test
    void emptyAndMissingFilesGiveEmptyPages() throws IOException {
        Path log = Files.writeString(dir.resolve("app.log"), "");
        try (RotatedLog rotated = new RotatedLog(log)) {
            assertThat(rotated.page(null, 10).lines()).isEmpty();
            assertThat(rotated.page(null, 10).next()).isNull();
        }
        try (RotatedLog none = new RotatedLog(dir.resolve("nothing.log"))) {
            assertThat(none.page(null, 10).lines()).isEmpty();
        }
    }

    @Test
    void linesAppendedWhilePagingDoNotMoveTheOlderPages() throws IOException {
        String content = text("app", 0, 50);
        Path log = Files.writeString(dir.resolve("app.log"), content);
        try (RotatedLog rotated = new RotatedLog(log, Options.defaults().withBlockSize(16))) {
            Page first = rotated.page(null, 10);
            Files.writeString(log, text("new", 0, 30), StandardOpenOption.APPEND);

            Page second = rotated.page(first.next(), 10);
            List<String> expected = expectedNewestFirst(content);
            assertThat(first.lines()).extracting(LogEntry::text).isEqualTo(expected.subList(0, 10));
            assertThat(second.lines()).extracting(LogEntry::text).isEqualTo(expected.subList(10, 20));

            // a fresh first page does show the new lines
            assertThat(rotated.page(null, 1).lines().get(0).text()).startsWith("new 0029");
        }
    }

    @Test
    void aFileThatGotShorterIsDetected() throws IOException {
        Path log = Files.writeString(dir.resolve("app.log"), text("app", 0, 50));
        try (RotatedLog rotated = new RotatedLog(log)) {
            Page first = rotated.page(null, 40);
            Files.writeString(log, text("app", 0, 5)); // truncated in place
            assertThatThrownBy(() -> rotated.page(first.next(), 10))
                    .isInstanceOfSatisfying(LogChangedException.class,
                            e -> assertThat(e.reason()).isEqualTo(LogChangedException.Reason.TRUNCATED));
        }
    }

    @Test
    void aNewFileInPlaceOfTheOldOneIsDetectedEvenWhenLonger() throws IOException {
        Path log = Files.writeString(dir.resolve("app.log"), text("app", 0, 50));
        try (RotatedLog rotated = new RotatedLog(log)) {
            Page first = rotated.page(null, 10);
            Files.writeString(log, text("other", 0, 80)); // rotated: new content, longer than the cursor position
            assertThatThrownBy(() -> rotated.page(first.next(), 10))
                    .isInstanceOfSatisfying(LogChangedException.class,
                            e -> assertThat(e.reason()).isEqualTo(LogChangedException.Reason.ROTATED));
        }
    }

    @Test
    void rotationShiftsFilesAndTheOldCursorIsRefused() throws IOException {
        Path log = Files.writeString(dir.resolve("app.log"), text("gen1", 0, 40));
        try (RotatedLog rotated = new RotatedLog(log)) {
            Page first = rotated.page(null, 10);
            Files.move(log, dir.resolve("app.log.1"));
            Files.writeString(log, text("gen2", 0, 3));
            assertThatThrownBy(() -> rotated.page(first.next(), 10)).isInstanceOf(LogChangedException.class);
            // starting over works and sees both generations
            assertThat(readAll(rotated, 25)).hasSize(43);
        }
    }

    private void rotate() throws IOException {
        Files.move(dir.resolve("app.log.1"), dir.resolve("app.log.2"));
        Files.move(dir.resolve("app.log"), dir.resolve("app.log.1"));
        Files.writeString(dir.resolve("app.log"), text("fresh", 0, 2));
    }

    @Test
    void rotationRightAfterAPageThatEndedAtAFileBoundaryIsNoticed() throws IOException {
        Files.writeString(dir.resolve("app.log"), text("b", 0, 10));
        Files.writeString(dir.resolve("app.log.1"), text("a", 0, 5));
        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"))) {
            Page first = rotated.page(null, 10); // exactly the whole newest file
            assertThat(first.next().before()).isEqualTo(Cursor.END);
            assertThat(rotated.page(first.next(), 10).lines()).hasSize(5);

            rotate(); // app.log.1 is now the file we have already read
            assertThatThrownBy(() -> rotated.page(first.next(), 10))
                    .isInstanceOfSatisfying(LogChangedException.class,
                            e -> assertThat(e.reason()).isEqualTo(LogChangedException.Reason.ROTATED));
        }
    }

    @Test
    void rotationInTheMiddleOfOneCallIsNoticed() throws IOException {
        Files.writeString(dir.resolve("app.log"), text("b", 0, 10));
        Files.writeString(dir.resolve("app.log.1"), text("a", 0, 5));
        AtomicInteger looked = new AtomicInteger();
        Options options = Options.defaults().withNanoClock(() -> { // asked once per line
            if (looked.incrementAndGet() == 5) {
                try {
                    rotate();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return 0;
        });
        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"), options)) {
            assertThatThrownBy(() -> rotated.search("nowhere", null, Duration.ofSeconds(9), 5, false))
                    .isInstanceOf(LogChangedException.class);
        }
    }

    @Test
    void namesThatAreNotRotationNumbersAreLeftOut() throws IOException {
        Files.writeString(dir.resolve("app.log"), "n0\n");
        Files.writeString(dir.resolve("app.log.1"), "n1\n");
        Files.writeString(dir.resolve("app.log.20261224"), "a date, not a number\n");
        Files.writeString(dir.resolve("app.log.99999999999"), "does not fit an int\n");
        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"))) {
            assertThat(rotated.files()).containsExactly("app.log", "app.log.1");
        }
    }

    @Test
    void severalFilesReadAsOneLogNewestFirst() throws IOException {
        String newest = text("c", 0, 30);
        String middle = text("b", 0, 25);
        String oldest = text("a", 0, 20);
        Files.writeString(dir.resolve("app.log"), newest);
        Files.writeString(dir.resolve("app.log.1"), middle);
        writeGz(dir.resolve("app.log.2.gz"), oldest);
        Files.writeString(dir.resolve("app.log.bak"), "must not be read\n");
        Files.writeString(dir.resolve("other.log"), "must not be read\n");

        List<String> expected = new ArrayList<>();
        expected.addAll(expectedNewestFirst(newest));
        expected.addAll(expectedNewestFirst(middle));
        expected.addAll(expectedNewestFirst(oldest));

        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"), Options.defaults().withBlockSize(32))) {
            assertThat(rotated.files()).containsExactly("app.log", "app.log.1", "app.log.2.gz");
            for (int size : new int[] {1, 7, 30, 31, 75, 1000}) {
                assertThat(readAll(rotated, size)).as("size %d", size).isEqualTo(expected);
            }
            Page across = rotated.page(null, 40);
            assertThat(across.lines().get(29).fileName()).isEqualTo("app.log");
            assertThat(across.lines().get(30).fileName()).isEqualTo("app.log.1");
        }
    }

    @Test
    void numbersAreOrderedAsNumbersAndPlainBeatsGzOfTheSameNumber() throws IOException {
        Files.writeString(dir.resolve("app.log"), "n0\n");
        Files.writeString(dir.resolve("app.log.2"), "n2\n");
        Files.writeString(dir.resolve("app.log.10"), "n10\n");
        writeGz(dir.resolve("app.log.1.gz"), "n1 gz\n");
        Files.writeString(dir.resolve("app.log.1"), "n1 plain\n");
        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"))) {
            assertThat(rotated.files()).containsExactly("app.log", "app.log.1", "app.log.2", "app.log.10");
            assertThat(readAll(rotated, 10)).containsExactly("n0", "n1 plain", "n2", "n10");
        }
    }

    @Test
    void worksWhenOnlyRotatedFilesExistAndGzIsUnpackedOnceAndRemovedOnClose() throws IOException {
        Path temp = Files.createDirectory(dir.resolve("scratch"));
        writeGz(dir.resolve("app.log.1.gz"), "x1\nx2\n");
        RotatedLog rotated = new RotatedLog(dir.resolve("app.log"), Options.defaults().withGzTempDir(temp));
        assertThat(readAll(rotated, 10)).containsExactly("x2", "x1");
        assertThat(readAll(rotated, 10)).containsExactly("x2", "x1");
        try (var listing = Files.walk(temp)) {
            assertThat(listing.filter(Files::isRegularFile).count()).isEqualTo(1);
        }
        rotated.close();
        try (var listing = Files.walk(temp)) {
            assertThat(listing.filter(Files::isRegularFile).count()).isZero();
        }
    }

    @Test
    void aGzThatUnpacksTooBigIsRefused() throws IOException {
        writeGz(dir.resolve("app.log.1.gz"), "z".repeat(10_000) + "\n");
        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"), Options.defaults().withMaxGzBytes(1000))) {
            assertThatThrownBy(() -> rotated.page(null, 5)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aGzFileReplacedBetweenCallsIsUnpackedAgain() throws IOException {
        Path gz = dir.resolve("app.log.1.gz");
        Path temp = Files.createDirectory(dir.resolve("scratch"));
        writeGz(gz, "old\n");
        try (RotatedLog rotated = new RotatedLog(dir.resolve("app.log"), Options.defaults().withGzTempDir(temp))) {
            assertThat(readAll(rotated, 5)).containsExactly("old");
            writeGz(dir.resolve("tmp.gz"), "brand new and longer\n");
            Files.move(dir.resolve("tmp.gz"), gz, StandardCopyOption.REPLACE_EXISTING);
            assertThat(readAll(rotated, 5)).containsExactly("brand new and longer");
            assertThat(unpackedCopies(temp)).as("the old copy is not kept").isEqualTo(1);
            Files.delete(gz);
            assertThat(readAll(rotated, 5)).isEmpty();
            assertThat(unpackedCopies(temp)).as("nothing kept for a .gz that is gone").isZero();
        }
    }

    @Test
    void badSizesAreRefused() throws IOException {
        Path log = Files.writeString(dir.resolve("app.log"), "a\n");
        try (RotatedLog rotated = new RotatedLog(log)) {
            assertThatThrownBy(() -> rotated.page(null, 0)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static long unpackedCopies(Path temp) throws IOException {
        try (var listing = Files.walk(temp)) {
            return listing.filter(Files::isRegularFile).count();
        }
    }

    static void writeGz(Path path, String content) throws IOException {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(path))) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
