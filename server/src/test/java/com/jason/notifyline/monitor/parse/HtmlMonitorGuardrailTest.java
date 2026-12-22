package com.jason.notifyline.monitor.parse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 掃原始碼與 {@code pom.xml} 的守門測試：對外請求只能經過 {@code ApiFetcher}，第三方網頁不可在後台執行腳本。 */
@DisplayName("HTML 監控守則")
class HtmlMonitorGuardrailTest {

    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|//[^\\n]*", Pattern.DOTALL);
    private static final Pattern JSOUP_NETWORKING = Pattern.compile(
            "Jsoup\\s*\\.\\s*(connect|newSession)|org\\.jsoup\\.(Connection|\\*|helper\\.HttpConnection)"
                    + "|static\\s+org\\.jsoup\\.Jsoup|Jsoup\\s*\\.\\s*parse\\s*\\(\\s*(new\\s+URL|URI)");

    @Test
    @DisplayName("主程式碼不使用 jsoup 的連線功能——那會繞過 OutboundUrlGuard")
    void mainCode_neverUsesJsoupNetworking() throws IOException {
        List<Path> offenders;
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            offenders = files.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> JSOUP_NETWORKING.matcher(codeOf(path)).find())
                    .toList();
        }

        assertThat(offenders).isEmpty();
    }

    @Test
    @DisplayName("jsoup 版號寫死，不用範圍或 LATEST")
    void jsoupVersion_isPinned() throws IOException {
        assertThat(Files.readString(Path.of("pom.xml")))
                .containsPattern("<jsoup\\.version>\\d+\\.\\d+\\.\\d+</jsoup\\.version>")
                .containsPattern("<artifactId>jsoup</artifactId>\\s*<version>\\$\\{jsoup\\.version}</version>");
    }

    @Test
    @DisplayName("後台預覽第三方網頁的 iframe 絕不可執行腳本（ADR-0015）")
    void previewFrame_neverAllowsScripts() {
        String js = codeOf(Path.of("src/main/resources/static/admin/assets/app.js"));

        assertThat(js).containsOnlyOnce("srcdoc = ")
                .containsOnlyOnce("'sandbox'")
                .contains("frame.setAttribute('sandbox', 'allow-same-origin');")
                .doesNotContain("allow-scripts", "innerHTML", "insertAdjacentHTML", "document.write");
    }

    private static String codeOf(Path path) {
        try {
            return COMMENTS.matcher(Files.readString(path)).replaceAll("");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
