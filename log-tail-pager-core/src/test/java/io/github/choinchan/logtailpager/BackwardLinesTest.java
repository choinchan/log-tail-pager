package io.github.choinchan.logtailpager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BackwardLinesTest {

    @TempDir
    Path dir;

    private static final String[] SAMPLES = {
            "",
            "\n",
            "\n\n",
            "a",
            "a\n",
            "a\nb",
            "a\r\nb\r\n",
            "\r\n",
            "첫 줄\n두 번째 줄입니다\n세 번째",
            "emoji \uD83D\uDE00 in the middle\n\uD83D\uDE00\uD83D\uDE00\n가\n",
            "mixed\r\nLF only\nand CR \r in the middle\r\n\r\n\nlast without break",
    };

    private List<LogLine> backwards(byte[] bytes, int block) throws IOException {
        Path file = Files.write(dir.resolve("t.log"), bytes);
        List<LogLine> out = new ArrayList<>();
        try (BackwardLines lines = new BackwardLines(file, bytes.length, block, 1 << 20)) {
            lines.forEachRemaining(out::add);
        }
        return out;
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 7, 64, 4096})
    void backwardsEqualsForwardAtEveryBlockSize(int block) throws IOException {
        for (String sample : SAMPLES) {
            byte[] bytes = sample.getBytes(StandardCharsets.UTF_8);
            List<LogLine> got = backwards(bytes, block);
            List<String> texts = new ArrayList<>(got.stream().map(LogLine::text).toList());
            Collections.reverse(texts);
            assertThat(texts).as("block %d, sample %s", block, sample).isEqualTo(Forward.lines(bytes));
            List<Long> offsets = new ArrayList<>(got.stream().map(LogLine::offset).toList());
            Collections.reverse(offsets);
            assertThat(offsets).as("offsets, block %d, sample %s", block, sample).isEqualTo(Forward.starts(bytes));
        }
    }

    @Test
    void koreanAndEmojiAreNotBrokenWhereverTheBlockEdgeFalls() throws IOException {
        String text = "가나다라마바사\n\uD83D\uDE00\uD83D\uDE01\uD83D\uDE02 끝\n한글\uD83D\uDE00";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (int block = 1; block <= bytes.length + 1; block++) {
            List<String> texts = new ArrayList<>(backwards(bytes, block).stream().map(LogLine::text).toList());
            Collections.reverse(texts);
            assertThat(texts).as("block %d", block).containsExactly("가나다라마바사", "\uD83D\uDE00\uD83D\uDE01\uD83D\uDE02 끝",
                    "한글\uD83D\uDE00");
            assertThat(String.join("", texts)).doesNotContain("\uFFFD");
        }
    }

    @Test
    void randomFilesAgreeWithForwardReading() throws IOException {
        String[] pieces = {"a", "b", "\n", "\r\n", "\r", "가", "\uD83D\uDE00", "é", " "};
        Random random = new Random(20261224);
        for (int round = 0; round < 400; round++) {
            StringBuilder sb = new StringBuilder();
            int length = random.nextInt(120);
            for (int i = 0; i < length; i++) {
                sb.append(pieces[random.nextInt(pieces.length)]);
            }
            byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
            int block = 1 + random.nextInt(20);
            List<String> texts = new ArrayList<>(backwards(bytes, block).stream().map(LogLine::text).toList());
            Collections.reverse(texts);
            assertThat(texts).as("round %d block %d", round, block).isEqualTo(Forward.lines(bytes));
        }
    }

    @Test
    void readsOnlyBeforeEnd() throws IOException {
        byte[] bytes = "one\ntwo\nthree\nfour\n".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(dir.resolve("e.log"), bytes);
        try (BackwardLines lines = new BackwardLines(file, 8, 3, 1024)) {
            List<String> got = new ArrayList<>();
            lines.forEachRemaining(l -> got.add(l.text()));
            assertThat(got).containsExactly("two", "one");
        }
    }

    @Test
    void aTooLongLineIsCutAtACharacterBoundaryAndFlagged() throws IOException {
        // 7 Korean letters = 21 bytes; limit 10 keeps 3 letters (9 bytes), not 3 letters plus a broken half
        byte[] bytes = "before\n가나다라마바사\nafter\n".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(dir.resolve("long.log"), bytes);
        for (int block : new int[] {1, 5, 4096}) {
            try (BackwardLines lines = new BackwardLines(file, bytes.length, block, 10)) {
                List<LogLine> got = new ArrayList<>();
                lines.forEachRemaining(got::add);
                assertThat(got).extracting(LogLine::text).containsExactly("after", "가나다", "before");
                assertThat(got).extracting(LogLine::truncated).containsExactly(false, true, false);
                assertThat(got.get(1).offset()).isEqualTo(7);
            }
        }
    }

    @Test
    void aTooLongLastLineWithoutBreakAndAHugeLineSpanningManyBlocks() throws IOException {
        String huge = "x".repeat(100_000);
        byte[] bytes = ("head\n" + huge + "\n" + huge).getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(dir.resolve("huge.log"), bytes);
        try (BackwardLines lines = new BackwardLines(file, bytes.length, 7, 50)) {
            List<LogLine> got = new ArrayList<>();
            lines.forEachRemaining(got::add);
            assertThat(got).extracting(LogLine::truncated).containsExactly(true, true, false);
            assertThat(got.get(0).text()).isEqualTo("x".repeat(50));
            assertThat(got.get(0).offset()).isEqualTo(5 + 100_000 + 1);
            assertThat(got.get(2).text()).isEqualTo("head");
        }
    }

    @Test
    void aFileShorterThanTheEndPositionIsReportedAsTruncated() throws IOException {
        Path file = Files.writeString(dir.resolve("s.log"), "abc\n");
        assertThatThrownBy(() -> new BackwardLines(file, 100, 8, 1024))
                .isInstanceOfSatisfying(LogChangedException.class,
                        e -> assertThat(e.reason()).isEqualTo(LogChangedException.Reason.TRUNCATED));
    }

    /** Windows refuses this rename while a RandomAccessFile is open, which would stop the logger from rotating. */
    @Test
    void theFileCanBeRenamedWhileItIsBeingRead() throws IOException {
        Path file = Files.writeString(dir.resolve("r.log"), "a\nb\nc\n");
        try (BackwardLines lines = new BackwardLines(file, 6, 2, 1024)) {
            assertThat(lines.next().text()).isEqualTo("c");
            Files.move(file, dir.resolve("r.log.1"));
            Files.writeString(file, "new\n");
            assertThat(lines.next().text()).isEqualTo("b");
            assertThat(lines.next().text()).isEqualTo("a");
            assertThat(lines.hasNext()).isFalse();
        }
    }

    @Test
    void bytesAppendedAfterOpeningDoNotChangeWhatIsRead() throws IOException {
        byte[] bytes = "a\nb\nc\n".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(dir.resolve("g.log"), bytes);
        try (BackwardLines lines = new BackwardLines(file, bytes.length, 2, 1024)) {
            assertThat(lines.next().text()).isEqualTo("c");
            Files.write(file, "d\ne\n".getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.APPEND);
            List<String> rest = new ArrayList<>();
            lines.forEachRemaining(l -> rest.add(l.text()));
            assertThat(rest).containsExactly("b", "a");
        }
    }
}
