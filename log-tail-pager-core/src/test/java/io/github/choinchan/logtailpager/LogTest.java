package io.github.choinchan.logtailpager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Without a bridge System.Logger ends in java.util.logging, so that is where these tests listen. */
class LogTest {

    @TempDir
    Path dir;

    private final Logger logger = Logger.getLogger(RotatedLog.class.getName());
    private final List<String> seen = Collections.synchronizedList(new ArrayList<>());
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord r) {
            seen.add(r.getLevel() + " " + r.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void listen() {
        logger.addHandler(handler);
    }

    @AfterEach
    void stop() {
        logger.removeHandler(handler);
    }

    @Test
    void aBrokenGzIsNamed() throws IOException {
        Files.writeString(dir.resolve("app.log"), "secret line\n");
        Files.writeString(dir.resolve("app.log.1.gz"), "not a gzip file");
        try (RotatedLog log = new RotatedLog(dir.resolve("app.log"))) {
            assertThatThrownBy(() -> log.search("secret query", null, Duration.ofSeconds(5), 5, false))
                    .isInstanceOf(UncheckedIOException.class);
        }
        assertThat(seen).hasSize(2).noneMatch(line -> line.contains("secret"));
        assertThat(seen.get(0)).startsWith("WARNING unpack failed file=")
                .contains("app.log.1.gz", "ZipException", "unpackedBytes=0");
        assertThat(seen.get(1)).startsWith("WARNING log read failed action=search log=");
    }

    @Test
    void aMissingDirectoryIsNamed() {
        try (RotatedLog log = new RotatedLog(dir.resolve("gone").resolve("app.log"))) {
            assertThatThrownBy(() -> log.page(null, 5)).isInstanceOf(UncheckedIOException.class);
        }
        assertThat(seen).singleElement().asString()
                .contains("log read failed action=page", "NoSuchFileException", "gone");
    }

    @Test
    void aChangedLogSaysWhichReaderPositionNoLongerFits() throws IOException {
        Path app = dir.resolve("app.log");
        Files.writeString(app, "secret 1\nsecret 2\nsecret 3\n");
        try (RotatedLog log = new RotatedLog(app)) {
            Cursor next = log.page(null, 1).next();
            Files.writeString(app, "new\n");
            assertThatThrownBy(() -> log.page(next, 1)).isInstanceOf(LogChangedException.class);
        }
        assertThat(seen).singleElement().asString()
                .contains("cursor refused action=page log=", "app.log reason=TRUNCATED", "cursor=file 0 byte 18")
                .doesNotContain("secret");
    }
}
