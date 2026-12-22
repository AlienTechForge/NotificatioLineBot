package com.jason.notifyline.monitor.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ApiMonitor.applyResponseFormat")
class ApiMonitorResponseFormatTest {

    private static final Instant T0 = Instant.parse("2026-12-22T00:00:00Z");
    private static final Instant T1 = T0.plusSeconds(60);
    private static final Instant T2 = T1.plusSeconds(60);

    /** 已經成功跑過一次、有基準的監控。 */
    private static ApiMonitor monitorWithBaseline(CompareMode mode) {
        boolean newItems = mode == CompareMode.NEW_ITEMS;
        ApiMonitor monitor = new ApiMonitor(
                "test monitor", 1L, "https://example.com/api", "GET", null, null, null, null,
                60, true, mode, "[]", newItems ? "/items" : null, newItems ? "/id" : null,
                "{{value.status}}", true, 0, null, T0);
        monitor.recordSuccess(T1, 60);
        monitor.applyFingerprint(new byte[]{1}, "{\"status\":\"OK\"}");
        return monitor;
    }

    @Test
    @DisplayName("新監控預設 JSON")
    void defaultsToJson() {
        assertThat(monitorWithBaseline(CompareMode.EXTRACTED).getResponseFormat()).isEqualTo(ResponseFormat.JSON);
    }

    @Test
    @DisplayName("格式改變：清掉比對基準，執行時間保留")
    void change_clearsBaseline() {
        ApiMonitor monitor = monitorWithBaseline(CompareMode.EXTRACTED);

        monitor.applyResponseFormat(ResponseFormat.HTML, T2);

        assertThat(monitor.getResponseFormat()).isEqualTo(ResponseFormat.HTML);
        assertThat(monitor.getLastFingerprint()).isNull();
        assertThat(monitor.getLastState()).isNull();
        assertThat(monitor.getLastRunAt()).isEqualTo(T1);
        assertThat(monitor.getUpdatedAt()).isEqualTo(T2);
    }

    @Test
    @DisplayName("格式沒變：什麼都不動")
    void unchanged_keepsBaseline() {
        ApiMonitor monitor = monitorWithBaseline(CompareMode.EXTRACTED);
        Instant updatedAt = monitor.getUpdatedAt();

        monitor.applyResponseFormat(ResponseFormat.JSON, T2);

        assertThat(monitor.getLastFingerprint()).containsExactly(1);
        assertThat(monitor.getLastState()).isEqualTo("{\"status\":\"OK\"}");
        assertThat(monitor.getUpdatedAt()).isEqualTo(updatedAt);
    }

    @Test
    @DisplayName("從 HTML 換回 NEW_ITEMS：視同沒跑過，下一次只記錄現有項目不通知")
    void changeToNewItems_alsoClearsLastRunAt() {
        ApiMonitor monitor = monitorWithBaseline(CompareMode.EXTRACTED);
        monitor.applyResponseFormat(ResponseFormat.HTML, T2);
        monitor.applyUpdate("test monitor", 1L, "https://example.com/api", "GET", null,
                60, true, CompareMode.NEW_ITEMS, "[]", "/items", "/id",
                "{{item.x}}", true, 0, null, T2);

        monitor.applyResponseFormat(ResponseFormat.JSON, T2);

        assertThat(monitor.getLastRunAt()).isNull();
        assertThat(monitor.getLastFingerprint()).isNull();
    }
}
