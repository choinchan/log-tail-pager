package io.github.choinchan.logtailpager.example;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
class LogsApiTest {

    static final Path ROOT = tempRoot();
    static final Path LOGS = ROOT.resolve("logs");
    static final String SECRET = "TOP-SECRET-CONTENT";

    private static Path tempRoot() {
        try {
            Path root = Files.createTempDirectory("logtail-example");
            Files.createDirectories(root.resolve("logs"));
            Files.writeString(root.resolve("secret.txt"), SECRET + "\n");
            Files.writeString(root.resolve("logs").resolve("private.log"), SECRET + " in a log that is not offered\n");
            root.toFile().deleteOnExit();
            return root;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("logtail.directory", LOGS::toString);
        registry.add("logtail.files", () -> "app.log");
    }

    @Autowired
    WebApplicationContext context;
    MockMvc mvc;

    @BeforeEach
    void setUp() throws IOException {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 45; i++) {
            sb.append(i % 10 == 0 ? "ERROR 실패 " + i : "INFO ok " + i).append('\n');
        }
        Files.writeString(LOGS.resolve("app.log"), sb.toString(), StandardCharsets.UTF_8);
        Files.deleteIfExists(LOGS.resolve("app.log.1"));
    }

    private String body(String url) throws Exception {
        MvcResult result = mvc.perform(get(url)).andExpect(status().isOk()).andReturn();
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void firstPageIsTheNewestLinesAndNextGoesBack() throws Exception {
        String first = body("/logs?size=10");
        List<String> texts = JsonPath.read(first, "$.lines[*].text");
        assertThat(texts).hasSize(10);
        assertThat(texts.get(0)).isEqualTo("INFO ok 44");
        assertThat(texts.get(9)).isEqualTo("INFO ok 35");

        String next = JsonPath.read(first, "$.next");
        List<String> older = JsonPath.read(body("/logs?size=10&before=" + next), "$.lines[*].text");
        assertThat(older.get(0)).isEqualTo("INFO ok 34");
    }

    @Test
    void walkingAllPagesGivesEveryLineOnceNewestFirst() throws Exception {
        List<String> all = new ArrayList<>();
        String before = "";
        do {
            String page = body("/logs?size=8&before=" + before);
            all.addAll(JsonPath.<List<String>>read(page, "$.lines[*].text"));
            before = JsonPath.read(page, "$.next") == null ? null : JsonPath.<String>read(page, "$.next");
        } while (before != null);
        assertThat(all).hasSize(45);
        assertThat(all.get(0)).isEqualTo("INFO ok 44");
        assertThat(all.get(44)).isEqualTo("ERROR 실패 0");
    }

    @Test
    void searchFindsNewestFirstAndHasNoNextWhenDone() throws Exception {
        String result = body("/logs/search?q=error");
        List<String> texts = JsonPath.read(result, "$.matches[*].line.text");
        assertThat(texts).containsExactly("ERROR 실패 40", "ERROR 실패 30", "ERROR 실패 20", "ERROR 실패 10", "ERROR 실패 0");
        assertThat(JsonPath.<Object>read(result, "$.next")).isNull();
        assertThat(JsonPath.<Integer>read(result, "$.linesScanned")).isEqualTo(45);
    }

    @Test
    void searchCanBeContinuedWithTheCursor() throws Exception {
        String first = body("/logs/search?q=ERROR&max=2");
        assertThat(JsonPath.<List<String>>read(first, "$.matches[*].line.text")).containsExactly("ERROR 실패 40", "ERROR 실패 30");
        String next = JsonPath.read(first, "$.next");
        String second = body("/logs/search?q=ERROR&max=10&before=" + next);
        assertThat(JsonPath.<List<String>>read(second, "$.matches[*].line.text")).containsExactly("ERROR 실패 20",
                "ERROR 실패 10", "ERROR 실패 0");
    }

    @Test
    void rotatedFilesAreFollowed() throws Exception {
        Files.writeString(LOGS.resolve("app.log.1"), "older one\nolder two\n");
        List<String> all = JsonPath.read(body("/logs?size=100"), "$.lines[*].text");
        assertThat(all).hasSize(47);
        assertThat(all.get(45)).isEqualTo("older two");
        assertThat(JsonPath.<String>read(body("/logs?size=100"), "$.lines[46].file")).isEqualTo("app.log.1");
    }

    @Test
    void onlyConfiguredNamesAreReadableAndPathTricksFail() throws Exception {
        String[] attempts = {"../secret.txt", "..%2Fsecret.txt", "..\\secret.txt", "app.log/../../secret.txt",
                "/etc/passwd", "C:/Windows/win.ini", "private.log", "secret.txt", "APP.LOG", "app.log%00.txt",
                "app.log ", ".", "..", "logs/app.log", "app.log.1"};
        for (String name : attempts) {
            MvcResult result = mvc.perform(get("/logs").param("file", name)).andReturn();
            assertThat(result.getResponse().getStatus()).as(name).isEqualTo(404);
            assertThat(result.getResponse().getContentAsString()).as(name).doesNotContain(SECRET);
            MvcResult search = mvc.perform(get("/logs/search").param("file", name).param("q", "TOP")).andReturn();
            assertThat(search.getResponse().getStatus()).as("search " + name).isEqualTo(404);
            assertThat(search.getResponse().getContentAsString()).as("search " + name).doesNotContain(SECRET);
        }
        mvc.perform(get("/logs?file=..%2Fsecret.txt")).andExpect(status().isNotFound());
        mvc.perform(get("/logs").param("file", "app.log")).andExpect(status().isOk());
    }

    @Test
    void badInputIs400AndAChangedLogIs409() throws Exception {
        mvc.perform(get("/logs?size=0")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs?size=99999")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs?size=abc")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs?before=not-a-cursor")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs?before=../../etc")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs?before=0.10.2147483647.0")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs/search")).andExpect(status().isBadRequest());
        mvc.perform(get("/logs/search?q=")).andExpect(status().isBadRequest());

        String next = JsonPath.read(body("/logs?size=10"), "$.next");
        Files.writeString(LOGS.resolve("app.log"), "tiny\n");
        mvc.perform(get("/logs?size=10&before=" + next)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRUNCATED"));
    }
}
