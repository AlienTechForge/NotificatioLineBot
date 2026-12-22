package com.jason.notifyline.admin;

import com.jason.notifyline.client.ClientService;
import com.jason.notifyline.monitor.domain.ApiMonitor;
import com.jason.notifyline.monitor.domain.ApiMonitorRepository;
import com.jason.notifyline.monitor.domain.ResponseFormat;
import com.jason.notifyline.support.PostgresIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 監控的回應格式：建立、更新、試跑三個端點的驗證，以及切換格式時的基準處理。
 *
 * <p>請求內容用 {@code Map} 組，不用 {@code AdminDto} 的 record——「欄位沒送」「送了不存在的值」
 * 這些情況 record 表達不出來。
 */
@DisplayName("後台監控 API：回應格式（整合）")
@AutoConfigureMockMvc
class AdminMonitorHtmlIT extends PostgresIntegrationTest {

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
    private ApiMonitorRepository monitors;
    @Autowired
    private ClientService clientService;
    @Autowired
    private ObjectMapper objectMapper;

    private String clientId;

    @BeforeEach
    void setUp() {
        clientId = clientService.create(ClientService.CreateClientCommand.forService("svc", null)).clientId();
    }

    // ------------------------------------------------------------ 輔助

    private static Map<String, Object> rule(Object... keysAndValues) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "status");
        for (int i = 0; i < keysAndValues.length; i += 2) {
            rule.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return rule;
    }

    /** 一份合法的 HTML 監控設定；{@code overrides} 逐欄覆寫。 */
    private Map<String, Object> request(Map<String, Object> overrides) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "monitor A");
        body.put("clientId", clientId);
        body.put("url", "https://target.example/order");
        body.put("method", "GET");
        body.put("intervalSeconds", 60);
        body.put("compareMode", "EXTRACTED");
        body.put("extractRules", List.of(rule("selector", "#order-status")));
        body.put("messageTemplate", "{{value.status}}");
        body.put("responseFormat", "HTML");
        body.putAll(overrides);
        return body;
    }

    private static Map<String, Object> jsonFormat() {
        Map<String, Object> overrides = new HashMap<>();
        overrides.put("responseFormat", "JSON");
        overrides.put("extractRules", List.of(rule("pointer", "/status")));
        return overrides;
    }

    private ResultActions send(MockHttpServletRequestBuilder builder, Map<String, Object> body) throws Exception {
        return mockMvc.perform(builder.with(user("admin").roles("ADMIN")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private Long create(Map<String, Object> overrides) throws Exception {
        String response = send(post("/admin/api/monitors"), request(overrides))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("data").get("id").asLong();
    }

    private ResultActions update(Long id, Map<String, Object> overrides) throws Exception {
        return send(put("/admin/api/monitors/{id}", id), request(overrides));
    }

    private void setBaseline(Long id) {
        ApiMonitor monitor = monitors.findById(id).orElseThrow();
        monitor.applyFingerprint(new byte[]{1, 2, 3}, "{\"status\": \"OK\"}");
        monitors.save(monitor);
    }

    /** 建立、更新、試跑都要擋，而且什麼都沒存。 */
    private void assertRejectedEverywhere(Map<String, Object> overrides) throws Exception {
        Long existing = create(jsonFormat());

        for (MockHttpServletRequestBuilder endpoint : List.of(
                post("/admin/api/monitors"),
                put("/admin/api/monitors/{id}", existing),
                post("/admin/api/monitors/test"))) {
            send(endpoint, request(overrides))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }

        assertThat(monitors.findAll()).singleElement()
                .satisfies(m -> assertThat(m.getResponseFormat()).isEqualTo(ResponseFormat.JSON));
    }

    // ------------------------------------------------------------ 儲存與回傳

    @Test
    @DisplayName("HTML 監控：建立後規則完整存下，列表回得出來")
    void htmlMonitor_roundTrips() throws Exception {
        Long id = create(Map.of("extractRules", List.of(
                rule("selector", "#order-status"),
                Map.of("name", "code", "selector", "input#st", "attribute", "data-status"))));

        assertThat(monitors.findById(id).orElseThrow().getResponseFormat()).isEqualTo(ResponseFormat.HTML);
        mockMvc.perform(get("/admin/api/monitors").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].responseFormat").value("HTML"))
                .andExpect(jsonPath("$.data[0].extractRules[0].selector").value("#order-status"))
                .andExpect(jsonPath("$.data[0].extractRules[0].attribute").isEmpty())
                .andExpect(jsonPath("$.data[0].extractRules[1].selector").value("input#st"))
                .andExpect(jsonPath("$.data[0].extractRules[1].attribute").value("data-status"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("responseFormat 沒送或為 null → JSON，建立與更新的回應、列表都會帶這個欄位")
    void missingFormat_isJson(boolean explicitNull) throws Exception {
        Map<String, Object> body = request(jsonFormat());
        body.remove("responseFormat");
        if (explicitNull) {
            body.put("responseFormat", null);
        }

        String created = send(post("/admin/api/monitors"), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.responseFormat").value("JSON"))
                .andReturn().getResponse().getContentAsString();
        JsonNode id = objectMapper.readTree(created).get("data").get("id");

        send(put("/admin/api/monitors/{id}", id.asLong()), body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.responseFormat").value("JSON"));
        mockMvc.perform(get("/admin/api/monitors").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$.data[0].responseFormat").value("JSON"));
    }

    // ------------------------------------------------------------ 驗證

    static Stream<Object> unknownFormats() {
        return Stream.of("XML", "html", "", " ", 2, true, List.of("HTML"));
    }

    @ParameterizedTest
    @MethodSource("unknownFormats")
    @DisplayName("responseFormat 不是 JSON／HTML → 400")
    void unknownFormat_rejected(Object format) throws Exception {
        assertRejectedEverywhere(Map.of("responseFormat", format));
    }

    @Test
    @DisplayName("responseFormat 是數字 → 400，不當成列舉的序號（0＝JSON、1＝HTML）")
    void numericFormat_rejected() throws Exception {
        Map<String, Object> zero = jsonFormat();
        zero.put("responseFormat", 0);

        assertRejectedEverywhere(zero);
        monitors.deleteAll();
        assertRejectedEverywhere(Map.of("responseFormat", 1));
    }

    static Stream<Arguments> invalidHtmlSettings() {
        List<Arguments> cases = new ArrayList<>();
        cases.add(arguments("WHOLE_BODY", Map.of("compareMode", "WHOLE_BODY")));
        cases.add(arguments("NEW_ITEMS",
                Map.of("compareMode", "NEW_ITEMS", "itemPointer", "/items", "itemKeyPointer", "/id")));
        cases.add(arguments("沒有 selector", rules(rule())));
        cases.add(arguments("selector 為 null", rules(rule("selector", null))));
        cases.add(arguments("多餘的 pointer", rules(rule("selector", "#s", "pointer", "/status"))));
        cases.add(arguments("空字串的 pointer", rules(rule("selector", "#s", "pointer", ""))));
        cases.add(arguments("第二條規則不合法",
                rules(rule("selector", "#s"), Map.of("name", "b", "selector", "div["))));
        for (String selector : List.of("", "  ", "a".repeat(501), "div[", "##",
                "p:matches(a+)", "p:matchesOwn(a)", "p:matchesWholeText(a)", "p:matchesWholeOwnText(a)",
                "p:matchesAttr(a)", "p:MATCHES(a)", "[class~=x]")) {
            cases.add(arguments("selector " + selector.substring(0, Math.min(30, selector.length())),
                    rules(rule("selector", selector))));
        }
        for (String attribute : List.of("", " ", "1abc", "data status", "a\"b", "-x", "屬性", "a".repeat(65),
                "href\n")) {
            cases.add(arguments("attribute " + attribute.strip(), rules(rule("selector", "#s", "attribute", attribute))));
        }
        return cases.stream();
    }

    @SafeVarargs
    private static Map<String, Object> rules(Map<String, Object>... rules) {
        return Map.of("extractRules", Arrays.asList(rules));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidHtmlSettings")
    @DisplayName("不合法的 HTML 監控設定 → 建立、更新、試跑都回 400")
    void invalidHtml_rejected(String description, Map<String, Object> overrides) throws Exception {
        assertRejectedEverywhere(overrides);
    }

    @ParameterizedTest
    @ValueSource(strings = {"value", "data-status", "_x", ":href", "xlink:href", "A.b-1"})
    @DisplayName("合法的屬性名稱可以存")
    void validAttribute_accepted(String attribute) throws Exception {
        create(rules(rule("selector", "#s", "attribute", attribute)));
        create(rules(rule("selector", "#s", "attribute", "a".repeat(64))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"selector", "attribute"})
    @DisplayName("JSON 監控的規則帶 selector 或 attribute → 400")
    void jsonRuleWithHtmlFields_rejected(String field) throws Exception {
        Map<String, Object> overrides = jsonFormat();
        overrides.put("extractRules", List.of(rule("pointer", "/status", field, "x")));

        assertRejectedEverywhere(overrides);
    }

    @Test
    @DisplayName("JSON 監控的規則帶 null 的 selector／attribute 沒關係")
    void jsonRuleWithNullHtmlFields_accepted() throws Exception {
        Map<String, Object> overrides = jsonFormat();
        overrides.put("extractRules", List.of(rule("pointer", "/status", "selector", null, "attribute", null)));

        create(overrides);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("HTML 監控沒有任何規則：建立與更新回 400（試跑可以，見 AdminMonitorHtmlTestEndpointIT）")
    void htmlWithoutRules_cannotBeSaved(boolean nullRules) throws Exception {
        Long existing = create(jsonFormat());
        Map<String, Object> overrides = new HashMap<>();
        overrides.put("extractRules", nullRules ? null : List.of());

        for (MockHttpServletRequestBuilder endpoint : List.of(
                post("/admin/api/monitors"), put("/admin/api/monitors/{id}", existing))) {
            send(endpoint, request(overrides))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }

        assertThat(monitors.findAll()).singleElement()
                .satisfies(m -> assertThat(m.getResponseFormat()).isEqualTo(ResponseFormat.JSON));
    }

    // ------------------------------------------------------------ 切換格式

    @Test
    @DisplayName("更新時改變格式：清掉比對基準（兩個方向都是）")
    void changingFormat_clearsBaseline() throws Exception {
        Long id = create(jsonFormat());

        for (Map<String, Object> next : List.of(Map.<String, Object>of(), jsonFormat())) {
            setBaseline(id);
            update(id, next).andExpect(status().isOk());

            ApiMonitor monitor = monitors.findById(id).orElseThrow();
            assertThat(monitor.getLastFingerprint()).isNull();
            assertThat(monitor.getLastState()).isNull();
        }
    }

    @Test
    @DisplayName("更新時格式不變：基準原封不動，即使改了選擇器")
    void sameFormat_keepsBaseline() throws Exception {
        Long id = create(Map.of());
        setBaseline(id);

        update(id, rules(rule("selector", ".other"))).andExpect(status().isOk());

        ApiMonitor monitor = monitors.findById(id).orElseThrow();
        assertThat(monitor.getLastFingerprint()).containsExactly(1, 2, 3);
        assertThat(monitor.getLastState()).isEqualTo("{\"status\": \"OK\"}");
    }
}
