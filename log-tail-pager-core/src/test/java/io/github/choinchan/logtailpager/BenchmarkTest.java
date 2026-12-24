package io.github.choinchan.logtailpager;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Off by default. Run:  mvn -pl log-tail-pager-core test -Dtest=BenchmarkTest -Dlogtail.bench=true
 * Optional: -Dlogtail.bench.mb=200
 */
@EnabledIfSystemProperty(named = "logtail.bench", matches = "true")
class BenchmarkTest {

    @TempDir
    Path dir;

    @Test
    void lastHundredLinesVersusReadingEverything() throws IOException {
        long targetBytes = Long.getLong("logtail.bench.mb", 200L) << 20;
        Path file = dir.resolve("big.log");
        long lines = write(file, targetBytes);
        long size = Files.size(file);
        System.out.printf("BENCH file=%.1f MB lines=%d%n", size / 1048576.0, lines);

        try (RotatedLog log = new RotatedLog(file)) {
            // the same 100 lines, two ways
            ArrayDeque<String> tail = readEverythingKeepLast(file, 100);
            Page page = log.page(null, 100);
            assertThat(page.lines()).hasSize(100);
            assertThat(page.lines().get(0).text()).isEqualTo(tail.getLast());
            assertThat(page.lines().get(99).text()).isEqualTo(tail.getFirst());

            double everything = median(5, () -> {
                try {
                    return readEverythingKeepLast(file, 100);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            double pager = median(5, () -> log.page(null, 100));
            System.out.printf("BENCH last100  read-everything=%.1f ms   pager=%.3f ms   (median of 5)%n", everything, pager);

            // a rare word that is about 5 MB from the end vs a word that is nowhere (worst case: whole file)
            double near = median(3, () -> log.search("marker-near-end", null, Duration.ofMinutes(5), 1, false));
            SearchResult nearResult = log.search("marker-near-end", null, Duration.ofMinutes(5), 1, false);
            double nowhere = median(3, () -> log.search("this text is nowhere", null, Duration.ofMinutes(5), 1, false));
            SearchResult nowhereResult = log.search("this text is nowhere", null, Duration.ofMinutes(5), 1, false);
            System.out.printf("BENCH search   found-near-end=%.1f ms (%d lines looked at)   nowhere=%.1f ms (%d lines)%n", near,
                    nearResult.linesScanned(), nowhere, nowhereResult.linesScanned());
            assertThat(nearResult.matches()).hasSize(1);
            assertThat(nowhereResult.matches()).isEmpty();

            SearchResult limited = log.search("this text is nowhere", null, Duration.ofMillis(200), 1, false);
            System.out.printf("BENCH search with 200 ms limit: looked at %d lines, timedOut=%s%n", limited.linesScanned(),
                    limited.timedOut());
        }
    }

    private static long write(Path file, long targetBytes) throws IOException {
        long written = 0;
        long n = 0;
        long nearEnd = targetBytes - (5L << 20);
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 1 << 20)) {
            while (written < targetBytes) {
                String line = "2026-12-24T10:" + String.format("%02d:%02d.%03d", (n / 60000) % 60, (n / 1000) % 60, n % 1000)
                        + " INFO  [http-nio-8080-exec-" + (n % 10) + "] c.e.shop.OrderService - order " + n
                        + " saved for customer " + (n * 7919 % 100000) + " 처리 완료\n";
                if (written > nearEnd && written - line.length() <= nearEnd + 200) {
                    line = line.replace("처리 완료", "marker-near-end");
                }
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                out.write(bytes);
                written += bytes.length;
                n++;
            }
        }
        return n;
    }

    private static ArrayDeque<String> readEverythingKeepLast(Path file, int keep) throws IOException {
        ArrayDeque<String> last = new ArrayDeque<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (last.size() == keep) {
                    last.removeFirst();
                }
                last.addLast(line);
            }
        }
        return last;
    }

    private static double median(int times, Supplier<Object> work) {
        double[] ms = new double[times];
        for (int i = 0; i < times; i++) {
            long t = System.nanoTime();
            work.get();
            ms[i] = (System.nanoTime() - t) / 1e6;
        }
        Arrays.sort(ms);
        return ms[times / 2];
    }
}
