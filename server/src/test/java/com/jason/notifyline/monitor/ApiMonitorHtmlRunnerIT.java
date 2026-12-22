package com.jason.notifyline.monitor;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.jason.notifyline.client.Client;
import com.jason.notifyline.client.ClientRepository;
import com.jason.notifyline.client.ClientService;
import com.jason.notifyline.client.Scope;
import com.jason.notifyline.common.TargetType;
import com.jason.notifyline.lineuser.LineUser;
import com.jason.notifyline.lineuser.LineUserRepository;
import com.jason.notifyline.monitor.domain.ApiMonitor;
import com.jason.notifyline.monitor.domain.ApiMonitorRepository;
import com.jason.notifyline.monitor.domain.ApiMonitorRun;
import com.jason.notifyline.monitor.domain.ApiMonitorRunRepository;
import com.jason.notifyline.monitor.domain.CompareMode;
import com.jason.notifyline.monitor.domain.ResponseFormat;
import com.jason.notifyline.monitor.domain.RunOutcome;
import com.jason.notifyline.monitor.fetch.DnsResolver;
import com.jason.notifyline.monitor.fetch.OutboundUrlGuard;
import com.jason.notifyline.monitor.session.SiteSessionService;
import com.jason.notifyline.notification.domain.Notification;
import com.jason.notifyline.notification.domain.NotificationRepository;
import com.jason.notifyline.support.PostgresIntegrationTest;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTML 監控的端到端行為：真的抓、真的解析、真的比對、真的寫資料庫與通知，做法同
 * {@link ApiMonitorRunnerIT}。
 *
 * <p>{@link OutboundUrlGuard} 只對 {@link #TARGET} 的連接埠放行，其他網址走真的檢查，
 * 所以 {@code BLOCKED_URL} 這條路徑也是真的。
 */
@DisplayName("ApiMonitorRunner（HTML，端到端）")
class ApiMonitorHtmlRunnerIT extends PostgresIntegrationTest {

    private static final int MAX_BODY_BYTES = 65_536;
    private static final String OWNER_ID = "U%032d".formatted(1);

    /** 放進回應內容、但不該出現在任何紀錄裡的字串。 */
    private static final String MARKER = "LEAK-MARKER-7f3a";

    private static final MockWebServer TARGET = new MockWebServer();

    /** 下一次 guard 檢查時（claim 之後、抓取之前）執行一次，用來模擬執行途中的編輯。 */
    private static final AtomicReference<Runnable> DURING_NEXT_RUN = new AtomicReference<>();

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

    @DynamicPropertySource
    static void monitorProperties(DynamicPropertyRegistry registry) {
        registry.add("app.monitor.enabled", () -> "false");
        registry.add("app.dispatch.enabled", () -> "false");
        registry.add("app.monitor.read-timeout", () -> "PT1S");
        registry.add("app.monitor.max-body-bytes", () -> String.valueOf(MAX_BODY_BYTES));
    }

    @TestConfiguration
    static class TargetOnlyGuardConfig {
        @Bean
        @Primary
        OutboundUrlGuard outboundUrlGuard(MonitorProperties properties, DnsResolver dnsResolver) {
            return new OutboundUrlGuard(properties, dnsResolver) {
                @Override
                public void check(URI uri) {
                    Runnable hook = DURING_NEXT_RUN.getAndSet(null);
                    if (hook != null) {
                        hook.run();
                    }
                    if (uri.getPort() != TARGET.getPort()) {
                        super.check(uri);
                    }
                }
            };
        }
    }

    @Autowired
    private ApiMonitorRunner runner;
    @Autowired
    private ApiMonitorRepository monitors;
    @Autowired
    private ApiMonitorRunRepository runs;
    @Autowired
    private NotificationRepository notifications;
    @Autowired
    private ClientRepository clientRepository;
    @Autowired
    private ClientService clientService;
    @Autowired
    private LineUserRepository lineUserRepository;
    @Autowired
    private SiteSessionService siteSessionService;
    @Autowired
    private Clock clock;

    private Long clientId;

    @BeforeEach
    void setUp() {
        LineUser owner = new LineUser(OWNER_ID, clock.instant());
        owner.setOwner(true, clock.instant());
        lineUserRepository.save(owner);

        var issued = clientService.create(new ClientService.CreateClientCommand(
                "monitor client", OWNER_ID, Set.of(Scope.NOTIFY_SELF, Scope.NOTIFY_OWNER), null, null, true));
        Client client = clientRepository.findByClientId(issued.clientId()).orElseThrow();
        client.setDefaultTarget(TargetType.OWNER, null, clock.instant());
        clientRepository.save(client);
        clientId = client.getId();
    }

    @AfterEach
    void reset() throws InterruptedException {
        DURING_NEXT_RUN.set(null);
        while (TARGET.takeRequest(1, TimeUnit.MILLISECONDS) != null) {
            // 丟掉，避免佇列殘留影響下一個測試
        }
    }

    // ------------------------------------------------------------ 輔助

    private static MockResponse.Builder response(int status, String contentType, String body) {
        return new MockResponse.Builder().code(status).addHeader("Content-Type", contentType).body(body);
    }

    private static MockResponse html(String body) {
        return response(200, "text/html; charset=UTF-8", body).build();
    }

    private static String page(String status) {
        return "<html><body><span id=\"order-status\">" + status + "</span></body></html>";
    }

    private static String rule(String selector) {
        return "{\"name\":\"status\",\"selector\":\"" + selector + "\"}";
    }

    private ApiMonitor createMonitor(ResponseFormat format, String url, String... rules) {
        ApiMonitor monitor = new ApiMonitor(
                "訂單監控", clientId, url, "GET", null, null, null, null,
                60, true, CompareMode.EXTRACTED, "[" + String.join(",", rules) + "]", null, null,
                "{{monitor.name}}：{{old.status}} → {{value.status}}",
                true, 0, null, clock.instant());
        monitor.applyResponseFormat(format, clock.instant());
        return monitors.save(monitor);
    }

    private Long createHtmlMonitor() {
        return createMonitor(ResponseFormat.HTML, TARGET.url("/order").toString(), rule("#order-status")).getId();
    }

    private ApiMonitor reload(Long id) {
        return monitors.findById(id).orElseThrow();
    }

    private ApiMonitorRun latestRun(Long id) {
        return runs.findAll().stream()
                .filter(run -> run.getMonitorId().equals(id))
                .max(Comparator.comparing(ApiMonitorRun::getId))
                .orElseThrow(() -> new AssertionError("monitor " + id + " 沒有任何執行紀錄"));
    }

    /** 立刻跑一輪，不管排程與退避。 */
    private void runNow(Long id) {
        ApiMonitor monitor = reload(id);
        monitor.lease(clock.instant().minusSeconds(1));
        monitors.save(monitor);
        assertThat(runner.runOnce()).isEqualTo(1);
    }

    private ApiMonitorRun run(Long id, MockResponse response) {
        TARGET.enqueue(response);
        runNow(id);
        return latestRun(id);
    }

    private static void assertFailed(ApiMonitorRun run, String errorMessage) {
        assertThat(run.getOutcome()).isEqualTo(RunOutcome.FAILED);
        assertThat(run.getErrorMessage()).isEqualTo(errorMessage);
        assertThat(run.getNotificationId()).isNull();
    }

    // ------------------------------------------------------------ 比對與通知

    @Test
    @DisplayName("第一次成功只記基準；值變更時發一則通知，內容照訊息範本")
    void baselineThenChange_notifiesOnce() {
        Long id = createHtmlMonitor();

        ApiMonitorRun first = run(id, html(page("待發貨")));
        assertThat(first.getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(first.getHttpStatus()).isEqualTo(200);
        assertThat(first.getNotificationId()).isNull();
        assertThat(notifications.count()).isZero();
        assertThat(reload(id).getLastFingerprint()).isNotNull();
        assertThat(reload(id).getLastState()).contains("待發貨");

        ApiMonitorRun second = run(id, html(page("已發貨")));
        assertThat(second.getOutcome()).isEqualTo(RunOutcome.CHANGED);

        List<Notification> sent = notifications.findAll();
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().getId()).isEqualTo(second.getNotificationId());
        assertThat(sent.getFirst().getPayload()).contains("訂單監控：待發貨 → 已發貨");
    }

    @Test
    @DisplayName("頁面其他地方變了、抽出的值沒變 → UNCHANGED")
    void unrelatedPageChange_isUnchanged() {
        Long id = createHtmlMonitor();
        run(id, html(page("待發貨")));

        ApiMonitorRun second = run(id, html("<html><head><meta name=\"csrf\" content=\"x9\"></head>"
                + "<body><p>廣告 12:34:56</p><div><b id=\"order-status\" class=\"n\">\n 待發貨 </b></div></body></html>"));

        assertThat(second.getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(notifications.count()).isZero();
    }

    @Test
    @DisplayName("取不到值 → PARSE_ERROR，明細列出規則名稱，基準不變、不發變更通知")
    void unmatched_failsAndKeepsBaseline() {
        Long id = createMonitor(ResponseFormat.HTML, TARGET.url("/order").toString(),
                "{\"name\":\"zeta\",\"selector\":\"#z\"}", rule("#order-status"),
                "{\"name\":\"alpha\",\"selector\":\"#order-status\",\"attribute\":\"data-a\"}").getId();
        run(id, html("<i id=\"z\">1</i><i id=\"order-status\" data-a=\"2\">待發貨</i>"));
        ApiMonitor before = reload(id);

        String changed = page("已發貨");
        ApiMonitorRun failed = run(id, html(changed));

        assertFailed(failed, "PARSE_ERROR: selector matched nothing: zeta,alpha; body length=" + changed.length());
        assertThat(reload(id).getLastFingerprint()).isEqualTo(before.getLastFingerprint());
        assertThat(reload(id).getLastState()).isEqualTo(before.getLastState());
        assertThat(notifications.count()).isZero();
    }

    @Test
    @DisplayName("失敗後恢復：跟失敗前的基準比，同值不通知、不同值才通知")
    void recovery_comparesWithBaselineBeforeFailure() {
        Long id = createHtmlMonitor();
        run(id, html(page("待發貨")));

        assertThat(run(id, html("<p>維護中</p>")).getOutcome()).isEqualTo(RunOutcome.FAILED);
        assertThat(run(id, html(page("待發貨"))).getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(notifications.count()).isZero();

        assertThat(run(id, html("<p>維護中</p>")).getOutcome()).isEqualTo(RunOutcome.FAILED);
        assertThat(run(id, html(page("已發貨"))).getOutcome()).isEqualTo(RunOutcome.CHANGED);
        assertThat(notifications.findAll()).singleElement()
                .satisfies(n -> assertThat(n.getPayload()).contains("訂單監控：待發貨 → 已發貨"));
    }

    @Test
    @DisplayName("元素存在但文字是空的：有效值，照常比對")
    void emptyText_isAValue() {
        Long id = createHtmlMonitor();

        assertThat(run(id, html(page(""))).getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(run(id, html(page("已發貨"))).getOutcome()).isEqualTo(RunOutcome.CHANGED);
    }

    @Test
    @DisplayName("頁面夾帶 NUL 字元也存得進資料庫")
    void nulCharacter_canBeStored() {
        Long id = createHtmlMonitor();

        assertThat(run(id, html(page("待\u0000發貨"))).getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(reload(id).getLastState()).contains("發貨");
    }

    // ------------------------------------------------------------ Content-Type 與抓取

    @Test
    @DisplayName("JSON 監控收到 200 的 HTML：仍然失敗，訊息與以前相同")
    void jsonMonitor_receivingHtml_stillFails() {
        Long id = createMonitor(ResponseFormat.JSON, TARGET.url("/api").toString(),
                "{\"name\":\"status\",\"pointer\":\"/status\"}").getId();

        assertFailed(run(id, html(page("待發貨"))),
                "NON_JSON_CONTENT_TYPE: content type: text/html; charset=UTF-8");
    }

    @Test
    @DisplayName("HTML 監控收到 JSON → NON_HTML_CONTENT_TYPE，基準不變")
    void htmlMonitor_receivingJson_failsAndKeepsBaseline() {
        Long id = createHtmlMonitor();
        run(id, html(page("待發貨")));
        ApiMonitor before = reload(id);

        assertFailed(run(id, response(200, "application/json", "{}").build()),
                "NON_HTML_CONTENT_TYPE: content type: application/json");
        assertThat(reload(id).getLastFingerprint()).isEqualTo(before.getLastFingerprint());
        assertThat(reload(id).getLastState()).isEqualTo(before.getLastState());
    }

    @Test
    @DisplayName("危險網址照樣被擋下，不發出請求")
    void blockedUrl() {
        int before = TARGET.getRequestCount();
        Long id = createMonitor(ResponseFormat.HTML, "http://127.0.0.1:1/order", rule("#order-status")).getId();

        runNow(id);

        assertThat(latestRun(id).getOutcome()).isEqualTo(RunOutcome.FAILED);
        assertThat(latestRun(id).getErrorMessage()).startsWith("BLOCKED_URL: ");
        assertThat(TARGET.getRequestCount()).isEqualTo(before);
    }

    @Test
    @DisplayName("站台登入狀態：請求帶上已存的 cookie，回應的 Set-Cookie 寫回，下一次用新的")
    void siteCookies_attachedAndWrittenBack() throws Exception {
        siteSessionService.importCookies(TARGET.url("/").host(), "sid=old");
        Long id = createHtmlMonitor();

        run(id, response(200, "text/html", page("待發貨")).addHeader("Set-Cookie", "sid=new; Path=/").build());
        run(id, html(page("待發貨")));

        RecordedRequest first = TARGET.takeRequest(1, TimeUnit.SECONDS);
        RecordedRequest second = TARGET.takeRequest(1, TimeUnit.SECONDS);
        assertThat(first.getHeaders().get("Cookie")).isEqualTo("sid=old");
        assertThat(second.getHeaders().get("Cookie")).isEqualTo("sid=new");
    }

    @Test
    @DisplayName("只抓頁面本身：不載入圖片、腳本、樣式，也不跟隨 meta refresh")
    void neverLoadsSubresources() throws Exception {
        String base = TARGET.url("/").toString();
        Long id = createHtmlMonitor();
        int before = TARGET.getRequestCount();

        ApiMonitorRun run = run(id, html("<html><head>"
                + "<meta http-equiv=\"refresh\" content=\"0;url=" + base + "next\">"
                + "<link rel=\"stylesheet\" href=\"" + base + "a.css\"><script src=\"" + base + "a.js\"></script>"
                + "</head><body><img src=\"" + base + "a.png\"><iframe src=\"" + base + "f\"></iframe>"
                + "<span id=\"order-status\">待發貨</span>"
                + "<script>document.getElementById('order-status').textContent='改掉'</script></body></html>"));

        assertThat(run.getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(reload(id).getLastState()).contains("待發貨");
        TARGET.takeRequest(1, TimeUnit.SECONDS);
        assertThat(TARGET.takeRequest(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(TARGET.getRequestCount() - before).isEqualTo(1);
    }

    // ------------------------------------------------------------ 切換格式

    @Test
    @DisplayName("換格式之後的第一次成功只記新基準，不發通知")
    void afterFormatChange_nextSuccessOnlyBaselines() {
        Long id = createMonitor(ResponseFormat.JSON, TARGET.url("/x").toString(),
                "{\"name\":\"status\",\"pointer\":\"/status\",\"selector\":null,\"attribute\":null}").getId();
        run(id, response(200, "application/json", "{\"status\":\"待發貨\"}").build());
        assertThat(reload(id).getLastState()).contains("待發貨");

        switchToHtml(id);

        assertThat(run(id, html(page("已發貨"))).getOutcome()).isEqualTo(RunOutcome.UNCHANGED);
        assertThat(notifications.count()).isZero();
        assertThat(reload(id).getLastState()).contains("已發貨");
    }

    @Test
    @DisplayName("執行途中換了格式：這一輪用舊格式得到的結果作廢，不會寫成新格式的基準")
    void formatChangedMidRun_resultIsDiscarded() {
        Long id = createMonitor(ResponseFormat.JSON, TARGET.url("/x").toString(),
                "{\"name\":\"status\",\"pointer\":\"/status\"}").getId();
        run(id, response(200, "application/json", "{\"status\":\"A\"}").build());
        long runsBefore = runs.count();

        DURING_NEXT_RUN.set(() -> switchToHtml(id));
        TARGET.enqueue(response(200, "application/json", "{\"status\":\"B\"}").build());
        runNow(id);

        assertThat(runs.count()).isEqualTo(runsBefore);
        assertThat(notifications.count()).isZero();
        assertThat(reload(id).getResponseFormat()).isEqualTo(ResponseFormat.HTML);
        assertThat(reload(id).getLastFingerprint()).isNull();
        assertThat(reload(id).getLastState()).isNull();
    }

    private void switchToHtml(Long id) {
        ApiMonitor monitor = reload(id);
        monitor.applyUpdate(monitor.getName(), clientId, monitor.getUrl(), "GET", null, 60, true,
                CompareMode.EXTRACTED, "[" + rule("#order-status") + "]", null, null,
                monitor.getMessageTemplate(), true, 0, null, clock.instant());
        monitor.applyResponseFormat(ResponseFormat.HTML, clock.instant());
        monitors.save(monitor);
    }

    // ------------------------------------------------------------ 回應內容不外洩

    /** HTML 監控每一種「已經收到（部分）回應內容」的失敗。 */
    enum FailureCase {
        WRONG_CONTENT_TYPE("NON_HTML_CONTENT_TYPE", response(200, "text/plain", MARKER).build()),
        REDIRECT("REDIRECT_NOT_ALLOWED",
                response(302, "text/html", MARKER).addHeader("Location", "/login?m=" + MARKER).build()),
        HTTP_ERROR("HTTP_ERROR", response(500, "text/html", MARKER).build()),
        TOO_LARGE("BODY_TOO_LARGE", html(MARKER + "x".repeat(MAX_BODY_BYTES))),
        NO_ELEMENT("PARSE_ERROR", html("<p class=\"" + MARKER + "\">" + MARKER + "</p>")),
        NO_ATTRIBUTE("PARSE_ERROR", html("<p id=\"order-status\" title=\"" + MARKER + "\">" + MARKER + "</p>")),
        TIMEOUT("TIMEOUT", response(200, "text/html", MARKER).headersDelay(2, TimeUnit.SECONDS).build());

        private final String reason;
        private final MockResponse response;

        FailureCase(String reason, MockResponse response) {
            this.reason = reason;
            this.response = response;
        }
    }

    @ParameterizedTest
    @EnumSource(FailureCase.class)
    @DisplayName("任何失敗都不把回應內容寫進失敗明細、log 或失敗通知")
    void failures_neverLeakBody(FailureCase failureCase) {
        Long id = createMonitor(ResponseFormat.HTML, TARGET.url("/order").toString(),
                "{\"name\":\"status\",\"selector\":\"#order-status\",\"attribute\":\"data-status\"}").getId();

        List<String> logged = captureLogs(() -> {
            // 連續三次，讓「連續失敗」通知也發出來
            for (int i = 0; i < 3; i++) {
                run(id, failureCase.response);
            }
        });

        List<ApiMonitorRun> failedRuns = runs.findAll();
        assertThat(failedRuns).hasSize(3).allSatisfy(run -> {
            assertThat(run.getOutcome()).isEqualTo(RunOutcome.FAILED);
            assertThat(run.getErrorMessage()).startsWith(failureCase.reason + ": ").doesNotContain(MARKER);
        });
        assertThat(notifications.findAll()).hasSize(1)
                .allSatisfy(n -> assertThat(n.getPayload()).doesNotContain(MARKER));
        // 先確認真的有收到 log，否則下一行永遠成立
        assertThat(logged).isNotEmpty();
        assertThat(logged).noneMatch(line -> line.contains(MARKER));
    }

    /** 收集執行期間的所有 log；本專案的 logger 開到最細，確保除錯等級也沒有內容。 */
    private static List<String> captureLogs(Runnable action) {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        Logger project = (Logger) LoggerFactory.getLogger("com.jason.notifyline");
        Level originalLevel = project.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        project.setLevel(Level.TRACE);
        root.addAppender(appender);
        try {
            action.run();
        } finally {
            root.detachAppender(appender);
            project.setLevel(originalLevel);
        }
        List<String> lines = new ArrayList<>();
        for (ILoggingEvent event : List.copyOf(appender.list)) {
            lines.add(event.getFormattedMessage() + " " + event.getMDCPropertyMap());
            for (IThrowableProxy t = event.getThrowableProxy(); t != null; t = t.getCause()) {
                lines.add(t.getClassName() + ": " + t.getMessage());
            }
        }
        return lines;
    }
}
