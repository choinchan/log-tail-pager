package io.github.choinchan.logtailpager.example;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class LogFilesTest {

    @Test
    void configuredNamesMustBePlainFileNames() {
        for (String bad : new String[] {"../x.log", "a/b.log", "..", ".", "", "/abs.log"}) {
            assertThatThrownBy(() -> new LogFiles("logs", List.of(bad))).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new LogFiles("logs", List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lookupIsExactMatchOnly() {
        LogFiles files = new LogFiles("logs", List.of("app.log", " web.log "));
        assertThat(files.names()).containsExactly("app.log", "web.log");
        assertThat(files.find("app.log")).isNotNull();
        assertThat(files.find("APP.LOG")).isNull();
        assertThat(files.find("../app.log")).isNull();
        assertThat(files.find(null)).isNotNull();
        files.close();
    }
}
