package com.jason.notifyline.admin;

import com.jason.notifyline.client.ClientRepository;
import com.jason.notifyline.client.ClientService;
import com.jason.notifyline.monitor.MonitorProperties;
import com.jason.notifyline.monitor.domain.ApiMonitor;
import com.jason.notifyline.monitor.domain.ApiMonitorRepository;
import com.jason.notifyline.monitor.domain.CompareMode;
import com.jason.notifyline.monitor.domain.ExtractRule;
import com.jason.notifyline.monitor.domain.ResponseFormat;
import com.jason.notifyline.monitor.fetch.DnsResolver;
import com.jason.notifyline.monitor.fetch.OutboundUrlGuard;
import com.jason.notifyline.support.PostgresIntegrationTest;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTML 監控的試跑端點。獨立成一個 Spring context 的理由同 {@link AdminMonitorTestEndpointIT}。 */
@DisplayName("後台監控 API：HTML 試跑（整合）")
@AutoConfigureMockMvc
class AdminMonitorHtmlTestEndpointIT extends PostgresIntegrationTest {

    private static final int MAX_TEST_BODY_BYTES = 256 * 1024;
    private static final MockWebServer TARGET = new MockWebServer();

    static {
        try {
            TARGET.start();
        } catch (IOException e) {
            throw new IllegalStateException("無法啟動打樁伺服器", e);
        }
    }

    @AfterAll
    static void stopTarget() throws IOException {
        TARGET.close();
    }

    @TestConfiguration
    static class NoopGuardConfig {
        @Bean
        @Primary
        OutboundUrlGuard outboundUrlGuard(MonitorProperties properties, DnsResolver dnsResolver) {
            return new OutboundUrlGuard(properties, dnsResolver) {
                @Override
                public void check(URI uri) {
                    // 放行 loopback 的打樁伺服器；真的檢查由 OutboundUrlGuardTest 覆蓋。
                }
            };
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.admin.username", () -> "admin");
        registry.add("app.admin.password", () -> "integration-test-password");
        registry.add("app.dispatch.enabled", () -> "false");
        registry.add("app.monitor.enabled", () -> "false");
        registry.add("app.line.api-base-url", () -> "http://127.0.0.1:1");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ApiMonitorRepository monitors;
    @Autowired
    private ClientRepository clientRepository;
    @Autowired
    private ClientService clientService;
    @Autowired
    private Clock clock;

    private Long monitorId;

    /** 先放一個有基準的監控，這樣「試跑沒有改任何東西」才驗得出來。 */
    @BeforeEach
    void setUp() {
        String clientId = clientService.create(ClientService.CreateClientCommand.forService("svc", null)).clientId();
        ApiMonitor monitor = new ApiMonitor(
                "訂單監控", clientRepository.findByClientId(clientId).orElseThrow().getId(),
                TARGET.url("/order").toString(), "GET", null, null, null, null,
                60, true, CompareMode.EXTRACTED, "[{\"name\":\"status\",\"selector\":\"#s\"}]", null, null,
                "{{value.status}}", true, 0, null, clock.instant());
        monitor.applyResponseFormat(ResponseFormat.HTML, clock.instant());
        monitor.applyFingerprint(new byte[]{1}, "{\"status\":\"舊值\"}");
        monitorId = monitors.save(monitor).getId();
    }

    private static ExtractRule rule(String name, String selector, String attribute) {
        return new ExtractRule(name, null, selector, attribute);
    }

    private static void enqueue(String contentType, String body) {
        TARGET.enqueue(new MockResponse.Builder().code(200).addHeader("Content-Type", contentType).body(body).build());
    }

    private JsonNode dryRun(ResponseFormat format, String template, ExtractRule... rules) throws Exception {
        return dryRun(format, template, List.of(rules));
    }

    private JsonNode dryRun(ResponseFormat format, String template, List<ExtractRule> rules) throws Exception {
        AdminDto.MonitorTestRequest request = new AdminDto.MonitorTestRequest(
                "訂單監控", TARGET.url("/order").toString(), "GET", null, null, null, CompareMode.EXTRACTED,
                rules, null, null, List.of(), template, monitorId, null, format);
        String response = mockMvc.perform(post("/admin/api/monitors/test")
                        .with(user("admin").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(response).get("data");
    }

    /** 每張資料表目前內容的雜湊。 */
    private Map<String, String> databaseContents() {
        Map<String, String> contents = new TreeMap<>();
        for (String table : jdbc.queryForList(
                "SELECT tablename FROM pg_tables WHERE schemaname = current_schema()", String.class)) {
            contents.put(table, jdbc.queryForObject(
                    "SELECT coalesce(md5(string_agg(t::text, ',' ORDER BY t::text)), '') FROM \"" + table + "\" t",
                    String.class));
        }
        return contents;
    }

    @Test
    @DisplayName("成功：回傳值、符合數、預覽訊息與原始碼，不寫入任何資料表")
    void success() throws Exception {
        String page = "<p id=\"s\"> 待發貨 </p><i class=\"c\" data-n=\"1\"></i><i class=\"c\" data-n=\"2\"></i>";
        enqueue("text/html; charset=UTF-8", page);
        Map<String, String> before = databaseContents();

        JsonNode data = dryRun(ResponseFormat.HTML, "{{monitor.name}}：{{value.status}}／{{value.count}}",
                rule("status", "#s", null), rule("count", ".c", "data-n"));

        assertThat(databaseContents()).isEqualTo(before);
        assertThat(before.get("api_monitor")).isNotEmpty();
        assertThat(data.get("ok").asBoolean()).isTrue();
        assertThat(data.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(data.get("failureReason").isNull()).isTrue();
        assertThat(data.get("values")).isEqualTo(objectMapper.readTree("{\"status\":\"待發貨\",\"count\":\"1\"}"));
        assertThat(data.get("selectorMatchCounts")).isEqualTo(objectMapper.readTree("{\"status\":1,\"count\":2}"));
        assertThat(data.get("renderedMessage").asString()).isEqualTo("訂單監控：待發貨／1");
        assertThat(data.get("body").asString()).isEqualTo(page);
        assertThat(data.get("bodyTruncated").asBoolean()).isFalse();
        assertThat(data.get("bodyOriginalLength").asInt())
                .isEqualTo(page.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    @DisplayName("600 KB 的頁面：原始碼完整回傳，不論有沒有選到東西")
    void largePage_notTruncated() throws Exception {
        String page = "<!--" + "a".repeat(600 * 1024) + "--><p id=\"s\">待發貨</p>";

        for (String selector : List.of("#s", "#none")) {
            enqueue("text/html", page);
            JsonNode data = dryRun(ResponseFormat.HTML, "{{value.status}}", rule("status", selector, null));

            assertThat(data.get("ok").asBoolean()).isEqualTo(selector.equals("#s"));
            assertThat(data.get("bodyTruncated").asBoolean()).isFalse();
            assertThat(data.get("body").asString()).isEqualTo(page);
            assertThat(data.get("bodyOriginalLength").asInt())
                    .isEqualTo(page.getBytes(StandardCharsets.UTF_8).length);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("沒有任何規則：只回傳網頁，不取值、不渲染訊息、不寫入任何資料表")
    void noRules_returnsPageOnly(boolean nullRules) throws Exception {
        String page = "<p id=\"s\">待發貨</p>";
        enqueue("text/html; charset=UTF-8", page);
        Map<String, String> before = databaseContents();

        JsonNode data = dryRun(ResponseFormat.HTML, "-", nullRules ? null : List.of());

        assertThat(databaseContents()).isEqualTo(before);
        assertThat(data).isEqualTo(objectMapper.readTree("""
                {"ok":true,"httpStatus":200,"failureReason":null,"failureDetail":null,
                 "values":{},"items":[],"renderedMessage":null,
                 "body":"<p id=\\"s\\">待發貨</p>","bodyTruncated":false,"bodyOriginalLength":%d,
                 "computedValues":{},"selectorMatchCounts":{}}"""
                .formatted(page.getBytes(StandardCharsets.UTF_8).length)));
    }

    @Test
    @DisplayName("沒有任何規則而抓取失敗：回應與有規則時相同")
    void noRules_fetchFailure() throws Exception {
        enqueue("application/json", "{}");
        JsonNode withRule = dryRun(ResponseFormat.HTML, "-", rule("status", "#s", null));
        enqueue("application/json", "{}");

        assertThat(dryRun(ResponseFormat.HTML, "-", List.of())).isEqualTo(withRule);
        assertThat(withRule.get("failureReason").asString()).isEqualTo("NON_HTML_CONTENT_TYPE");
    }

    @Test
    @DisplayName("JSON 試跑仍截斷在 256 KB；沒有規則時照舊渲染訊息")
    void json_unchanged() throws Exception {
        enqueue("application/json", "{\"a\":\"" + "x".repeat(MAX_TEST_BODY_BYTES) + "\"}");

        JsonNode data = dryRun(ResponseFormat.JSON, "固定文字", List.of());

        assertThat(data.get("ok").asBoolean()).isTrue();
        assertThat(data.get("renderedMessage").asString()).isEqualTo("固定文字");
        assertThat(data.get("bodyTruncated").asBoolean()).isTrue();
        assertThat(data.get("body").asString()).hasSize(MAX_TEST_BODY_BYTES);
    }

    @Test
    @DisplayName("有規則沒取到：PARSE_ERROR，列出名稱與每條規則的符合數，並回傳原始碼")
    void unmatched() throws Exception {
        String page = "<p id=\"s\">待發貨</p>";
        enqueue("text/html", page);
        Map<String, String> before = databaseContents();

        JsonNode data = dryRun(ResponseFormat.HTML, "{{value.status}}",
                rule("missing", "#none", null), rule("status", "#s", null), rule("attr", "#s", "data-x"));

        assertThat(databaseContents()).isEqualTo(before);
        assertThat(data.get("ok").asBoolean()).isFalse();
        assertThat(data.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(data.get("failureReason").asString()).isEqualTo("PARSE_ERROR");
        assertThat(data.get("failureDetail").asString())
                .isEqualTo("selector matched nothing: missing,attr; body length=" + page.length());
        assertThat(data.get("selectorMatchCounts"))
                .isEqualTo(objectMapper.readTree("{\"missing\":0,\"status\":1,\"attr\":1}"));
        assertThat(data.get("body").asString()).isEqualTo(page);
        assertThat(data.get("bodyOriginalLength").asInt()).isEqualTo(page.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    @DisplayName("Content-Type 不對：不回傳內容")
    void wrongContentType() throws Exception {
        enqueue("application/json", "{}");

        JsonNode data = dryRun(ResponseFormat.HTML, "{{value.status}}", rule("status", "#s", null));

        assertThat(data.get("ok").asBoolean()).isFalse();
        assertThat(data.get("failureReason").asString()).isEqualTo("NON_HTML_CONTENT_TYPE");
        assertThat(data.get("body").isNull()).isTrue();
        assertThat(data.get("selectorMatchCounts").isEmpty()).isTrue();
    }

    @Test
    @DisplayName("JSON 試跑的回應不變，只多一個空的 selectorMatchCounts")
    void jsonShape_unchanged() throws Exception {
        ExtractRule pointer = new ExtractRule("status", "/status");

        enqueue("application/json", "{\"status\":\"OK\"}");
        assertThat(dryRun(ResponseFormat.JSON, "{{value.status}}", pointer)).isEqualTo(objectMapper.readTree("""
                {"ok":true,"httpStatus":200,"failureReason":null,"failureDetail":null,
                 "values":{"status":"OK"},"items":[],"renderedMessage":"OK",
                 "body":"{\\"status\\":\\"OK\\"}","bodyTruncated":false,"bodyOriginalLength":15,
                 "computedValues":{},"selectorMatchCounts":{}}"""));

        // 壞掉的 JSON：維持不回傳狀態碼與內容
        enqueue("application/json", "{oops");
        assertThat(dryRun(ResponseFormat.JSON, "{{value.status}}", pointer)).isEqualTo(objectMapper.readTree("""
                {"ok":false,"httpStatus":null,"failureReason":"PARSE_ERROR","failureDetail":"body length=5",
                 "values":{},"items":[],"renderedMessage":null,
                 "body":null,"bodyTruncated":false,"bodyOriginalLength":0,
                 "computedValues":{},"selectorMatchCounts":{}}"""));
    }
}
