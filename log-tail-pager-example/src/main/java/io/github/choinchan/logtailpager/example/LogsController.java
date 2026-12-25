package io.github.choinchan.logtailpager.example;

import io.github.choinchan.logtailpager.Cursor;
import io.github.choinchan.logtailpager.LogEntry;
import io.github.choinchan.logtailpager.Page;
import io.github.choinchan.logtailpager.RotatedLog;
import io.github.choinchan.logtailpager.SearchResult;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/logs")
class LogsController {

    private static final Logger LOG = LoggerFactory.getLogger(LogsController.class);
    private static final int MAX_SIZE = 1000;

    private final LogFiles files;
    private final Duration searchLimit;

    LogsController(LogFiles files, @Value("${logtail.search-seconds:2}") long searchSeconds) {
        this.files = files;
        this.searchLimit = Duration.ofSeconds(searchSeconds);
    }

    record Line(String file, long offset, String text, boolean truncated) {
        static Line of(LogEntry e) {
            return new Line(e.fileName(), e.offset(), e.text(), e.truncated());
        }
    }

    record PageBody(List<Line> lines, String next) {
    }

    record Hit(Line line, String snippet) {
    }

    record SearchBody(List<Hit> matches, String next, long linesScanned, boolean timedOut) {
    }

    /** Newest lines first. Pass the returned {@code next} as {@code before} to go further back. */
    @GetMapping
    PageBody lines(@RequestParam(required = false) String file, @RequestParam(required = false) String before,
            @RequestParam(defaultValue = "100") int size) {
        RotatedLog log = files.find(file);
        if (log == null) {
            throw new UnknownLogException();
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalArgumentException("size must be 1.." + MAX_SIZE);
        }
        Page page = log.page(cursor(before), size);
        return new PageBody(page.lines().stream().map(Line::of).toList(), encode(page.next()));
    }

    /** Looks from the newest line backwards for at most {@code logtail.search-seconds}; continue with {@code next}. */
    @GetMapping("/search")
    SearchBody search(@RequestParam(required = false) String file, @RequestParam String q,
            @RequestParam(required = false) String before, @RequestParam(defaultValue = "20") int max,
            @RequestParam(defaultValue = "true") boolean ignoreCase) {
        RotatedLog log = files.find(file);
        if (log == null) {
            throw new UnknownLogException();
        }
        if (max < 1 || max > MAX_SIZE) {
            throw new IllegalArgumentException("max must be 1.." + MAX_SIZE);
        }
        SearchResult result = log.search(q, cursor(before), searchLimit, max, ignoreCase);
        if (result.timedOut()) {
            LOG.info("log search stopped by time limit limit={} linesScanned={} matches={}", searchLimit,
                    result.linesScanned(), result.matches().size());
        }
        return new SearchBody(
                result.matches().stream().map(m -> new Hit(Line.of(m.entry()), m.snippet())).toList(),
                encode(result.next()), result.linesScanned(), result.timedOut());
    }

    private static Cursor cursor(String text) {
        return text == null || text.isEmpty() ? null : Cursor.parse(text);
    }

    private static String encode(Cursor cursor) {
        return cursor == null ? null : cursor.encode();
    }
}
