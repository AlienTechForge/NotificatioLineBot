package com.jason.notifyline.monitor.domain;

import com.jason.notifyline.support.PostgresIntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V8 對「已經有監控的資料庫」的影響。在另一個 schema 裡先升到 V7、放一筆舊資料、再升到 V8，
 * 不動其他測試共用的 schema。
 */
@DisplayName("V8：監控的回應格式")
class MonitorResponseFormatMigrationIT extends PostgresIntegrationTest {

    private static final String SCHEMA = "v8_upgrade";
    private static final String LEGACY_RULES = "[{\"name\": \"status\", \"pointer\": \"/status\"}]";

    @DynamicPropertySource
    static void disableSchedulers(DynamicPropertyRegistry registry) {
        registry.add("app.monitor.enabled", () -> "false");
        registry.add("app.dispatch.enabled", () -> "false");
    }

    @Autowired
    private DataSource dataSource;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    private void migrateTo(String version) {
        Flyway.configure().dataSource(dataSource).schemas(SCHEMA).target(version).load().migrate();
    }

    private void insertMonitor(String name, String compareMode) {
        jdbc.update("INSERT INTO " + SCHEMA + ".api_monitor "
                + "(name, client_id, url, interval_seconds, compare_mode, extract_rules, item_pointer, "
                + "item_key_pointer, message_template, next_run_at, last_fingerprint, last_state) "
                + "SELECT ?, id, 'https://target.example/api', 60, ?, ?::jsonb, '/items', '/id', '{{value.status}}', "
                + "now(), '\\x01'::bytea, '{\"status\": \"OK\"}'::jsonb FROM " + SCHEMA + ".client",
                name, compareMode, LEGACY_RULES);
    }

    private void setFormat(String name, String format) {
        jdbc.update("UPDATE " + SCHEMA + ".api_monitor SET response_format = ? WHERE name = ?", format, name);
    }

    @Test
    @DisplayName("既有監控全部變成 JSON，其他欄位不變；CHECK 擋下未知格式與 HTML 整頁比對")
    void upgradeFromV7() {
        migrateTo("7");
        jdbc.update("INSERT INTO " + SCHEMA + ".client (client_id, name, secret_ciphertext, secret_iv, status) "
                + "VALUES ('cli_legacy', 'legacy', '\\x00'::bytea, '\\x00'::bytea, 'ACTIVE')");
        insertMonitor("extracted", "EXTRACTED");
        insertMonitor("whole", "WHOLE_BODY");
        insertMonitor("items", "NEW_ITEMS");
        String columnsBefore = "SELECT string_agg((to_jsonb(m) - 'response_format')::text, ',' ORDER BY id) FROM "
                + SCHEMA + ".api_monitor m";
        String before = jdbc.queryForObject(columnsBefore, String.class);

        migrateTo("8");

        assertThat(jdbc.queryForObject(columnsBefore, String.class)).isEqualTo(before).contains("/status");
        assertThat(jdbc.queryForList("SELECT response_format FROM " + SCHEMA + ".api_monitor", String.class))
                .containsExactly("JSON", "JSON", "JSON");

        assertThatThrownBy(() -> setFormat("extracted", "XML"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("api_monitor_format_chk");
        for (String mode : new String[]{"whole", "items"}) {
            assertThatThrownBy(() -> setFormat(mode, "HTML"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("api_monitor_html_mode_chk");
        }
        assertThatCode(() -> setFormat("extracted", "HTML")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("舊版程式不帶這個欄位寫入時得到 JSON（回退安全）")
    void insertWithoutColumn_defaultsToJson() {
        migrateTo("8");
        jdbc.update("INSERT INTO " + SCHEMA + ".client (client_id, name, secret_ciphertext, secret_iv, status) "
                + "VALUES ('cli_legacy', 'legacy', '\\x00'::bytea, '\\x00'::bytea, 'ACTIVE')");
        insertMonitor("old-version", "WHOLE_BODY");

        Map<String, Object> row = jdbc.queryForMap("SELECT response_format FROM " + SCHEMA + ".api_monitor");

        assertThat(row).containsEntry("response_format", "JSON");
    }
}
