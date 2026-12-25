package io.github.choinchan.logtailpager.example;

import io.github.choinchan.logtailpager.RotatedLog;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The only logs the API can show: the names listed in {@code logtail.files}.
 *
 * <p>A request never builds a path. It gives a name, and the name must be exactly one of the configured
 * names; anything else (including {@code ../x}, absolute paths, other casing) is simply "not on the list".
 */
@Component
class LogFiles {

    private static final Logger log = LoggerFactory.getLogger(LogFiles.class);

    private final Map<String, RotatedLog> byName = new LinkedHashMap<>();

    LogFiles(@Value("${logtail.directory}") String directory, @Value("${logtail.files}") List<String> names) {
        Path root = Path.of(directory).toAbsolutePath().normalize();
        for (String name : names) {
            String clean = name.trim();
            if (clean.isEmpty() || !clean.equals(Path.of(clean).getFileName().toString()) || clean.equals("..")
                    || clean.equals(".")) {
                throw new IllegalArgumentException("logtail.files must be plain file names, got: " + name);
            }
            Path path = root.resolve(clean);
            byName.put(clean, new RotatedLog(path));
            if (Files.isReadable(path)) {
                log.info("log offered path={}", path);
            } else {
                log.warn("log offered but missing or not readable path={}", path);
            }
        }
        if (byName.isEmpty()) {
            throw new IllegalArgumentException("logtail.files must name at least one file");
        }
    }

    /** @return the log, or null when the name is not on the list (a null name means the first configured one) */
    RotatedLog find(String name) {
        if (name == null) {
            return byName.values().iterator().next();
        }
        return byName.get(name);
    }

    Set<String> names() {
        return byName.keySet();
    }

    @PreDestroy
    void close() {
        byName.values().forEach(RotatedLog::close);
    }
}
