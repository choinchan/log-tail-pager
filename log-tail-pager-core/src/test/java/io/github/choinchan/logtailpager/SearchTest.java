package io.github.choinchan.logtailpager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SearchTest {

    @TempDir
    Path dir;

    Path log;

    @BeforeEach
    void setUp() throws IOException {
        StringBuilder newest = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            newest.append(i % 17 == 0 ? "ERROR 장애 번호 " + i + " Timeout while calling\n" : "INFO ok " + i + " \uD83D\uDE00\n");
        }
        StringBuilder older = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            older.append(i % 23 == 0 ? "error old " + i + "\n" : "debug old " + i + "\n");
        }
        log = Files.writeString(dir.resolve("app.log"), newest.toString());
        Files.writeString(dir.resolve("app.log.1"), older.toString());
    }

    private SearchResult all(RotatedLog rotated, String query, boolean ignoreCase) {
        return rotated.search(query, null, Duration.ofHours(1), 1_000_000, ignoreCase);
    }

    @Test
    void findsNewestFirstAcrossFilesAndKeepsTheLineAndFile() {
        try (RotatedLog rotated = new RotatedLog(log, Options.defaults().withBlockSize(50))) {
            SearchResult result = all(rotated, "ERROR", false);
            assertThat(result.matches()).hasSize(18); // 0,17,...,289 in app.log
            assertThat(result.matches().get(0).entry().text()).isEqualTo("ERROR 장애 번호 289 Timeout while calling");
            assertThat(result.matches().get(0).entry().fileName()).isEqualTo("app.log");
            assertThat(result.next()).isNull();
            assertThat(result.timedOut()).isFalse();
            assertThat(result.linesScanned()).isEqualTo(500);
        }
    }

    @Test
    void ignoreCaseIsOptional() {
        try (RotatedLog rotated = new RotatedLog(log)) {
            assertThat(all(rotated, "error", false).matches()).hasSize(9); // only the lowercase ones in app.log.1
            assertThat(all(rotated, "error", true).matches()).hasSize(27);
            assertThat(all(rotated, "timeout", true).matches()).hasSize(18);
        }
    }

    @Test
    void snippetShowsTheTextAroundTheMatch() throws IOException {
        Files.writeString(log, "short line with needle here\n" + "x".repeat(100) + "NEEDLE" + "y".repeat(100) + "\n");
        try (RotatedLog rotated = new RotatedLog(log)) {
            List<SearchResult.Match> found = all(rotated, "needle", true).matches();
            assertThat(found.get(0).snippet()).isEqualTo("..." + "x".repeat(40) + "NEEDLE" + "y".repeat(40) + "...");
            assertThat(found.get(1).snippet()).isEqualTo("short line with needle here");
        }
    }

    @Test
    void snippetDoesNotCutAnEmojiInHalf() {
        String text = "\uD83D\uDE00".repeat(60) + "target" + "\uD83D\uDE00".repeat(60);
        String snippet = Snippets.around(text, text.indexOf("target"), 6, 41);
        assertThat(snippet).doesNotContain("\uFFFD");
        for (int i = 0; i < snippet.length(); i++) {
            char c = snippet.charAt(i);
            if (Character.isHighSurrogate(c)) {
                assertThat(Character.isLowSurrogate(snippet.charAt(i + 1))).isTrue();
                i++;
            } else {
                assertThat(Character.isLowSurrogate(c)).as("lone low surrogate at %d", i).isFalse();
            }
        }
    }

    @Test
    void continuingAfterEveryTimeoutGivesTheSameMatchesAsOneLongSearch() {
        try (RotatedLog rotated = new RotatedLog(log, Options.defaults().withBlockSize(40))) {
            SearchResult whole = all(rotated, "error", true);
            List<SearchResult.Match> pieces = new ArrayList<>();
            Cursor cursor = null;
            int calls = 0;
            long scanned = 0;
            do {
                SearchResult part = rotated.search("error", cursor, Duration.ZERO, 1_000_000, true);
                pieces.addAll(part.matches());
                scanned += part.linesScanned();
                assertThat(part.linesScanned()).isEqualTo(1); // zero time still moves one line forward
                cursor = part.next();
                calls++;
            } while (cursor != null);
            assertThat(pieces).isEqualTo(whole.matches());
            assertThat(calls).isEqualTo(500);
            assertThat(scanned).isEqualTo(whole.linesScanned());
        }
    }

    @Test
    void aFakeClockStopsAfterTheGivenTimeAndSaysSo() {
        AtomicLong now = new AtomicLong();
        // every look at the clock costs 1 ms
        Options options = Options.defaults().withNanoClock(() -> now.addAndGet(1_000_000));
        try (RotatedLog rotated = new RotatedLog(log, options)) {
            SearchResult part = rotated.search("nothing like this", null, Duration.ofMillis(50), 10, false);
            assertThat(part.matches()).isEmpty();
            assertThat(part.timedOut()).isTrue();
            assertThat(part.next()).isNotNull();
            assertThat(part.linesScanned()).isBetween(20L, 60L);
            SearchResult rest = rotated.search("nothing like this", part.next(), Duration.ofHours(1), 10, false);
            assertThat(rest.next()).isNull();
            assertThat(part.linesScanned() + rest.linesScanned()).isEqualTo(500);
        }
    }

    @Test
    void maxMatchesStopsAndTheCursorContinuesWithoutRepeatsOrGaps() {
        try (RotatedLog rotated = new RotatedLog(log)) {
            SearchResult whole = all(rotated, "ERROR", true);
            List<SearchResult.Match> pieces = new ArrayList<>();
            Cursor cursor = null;
            do {
                SearchResult part = rotated.search("ERROR", cursor, Duration.ofHours(1), 4, true);
                assertThat(part.matches().size()).isLessThanOrEqualTo(4);
                pieces.addAll(part.matches());
                cursor = part.next();
            } while (cursor != null);
            assertThat(pieces).isEqualTo(whole.matches());
        }
    }

    @Test
    void noMatchLooksAtEverythingAndHasNoCursor() {
        try (RotatedLog rotated = new RotatedLog(log)) {
            SearchResult result = all(rotated, "never appears", true);
            assertThat(result.matches()).isEmpty();
            assertThat(result.next()).isNull();
            assertThat(result.linesScanned()).isEqualTo(500);
        }
    }

    @Test
    void emptyQueryIsRefused() {
        try (RotatedLog rotated = new RotatedLog(log)) {
            assertThatThrownBy(() -> rotated.search("", null, Duration.ofSeconds(1), 5, false))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void searchWithACursorFromAChangedFileIsRefused() throws IOException {
        try (RotatedLog rotated = new RotatedLog(log)) {
            SearchResult first = rotated.search("ERROR", null, Duration.ofHours(1), 2, false);
            Files.writeString(log, "completely different content that is also quite long, longer than the old position? "
                    .repeat(500));
            assertThatThrownBy(() -> rotated.search("ERROR", first.next(), Duration.ofHours(1), 2, false))
                    .isInstanceOf(LogChangedException.class);
        }
    }

    @Test
    void rotationDuringASearchInsideOneFileIsNoticedInsteadOfHandingBackAWrongCursor() {
        AtomicLong calls = new AtomicLong();
        Options rotateOnThirdLook = Options.defaults().withNanoClock(() -> {
            if (calls.incrementAndGet() == 3) {
                try {
                    Files.move(log, dir.resolve("app.log.1"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    Files.writeString(log, "new file, longer than the old position\n".repeat(2000));
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            return calls.get();
        });
        try (RotatedLog rotated = new RotatedLog(log, rotateOnThirdLook)) {
            assertThatThrownBy(() -> {
                SearchResult first = rotated.search("Timeout", null, Duration.ofHours(1), 2, false);
                rotated.search("Timeout", first.next(), Duration.ofHours(1), 2, false);
            }).isInstanceOf(LogChangedException.class);
        }
    }
}
