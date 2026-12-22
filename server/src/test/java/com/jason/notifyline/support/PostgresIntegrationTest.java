package com.jason.notifyline.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 整合測試共用基底：真的 PostgreSQL + 完整 Flyway migration。
 *
 * <p>用 Testcontainers 而不是 H2 —— 專案用到 {@code TEXT[]}、{@code JSONB}、
 * {@code INET}、partial index 與 {@code FOR UPDATE SKIP LOCKED}，這些在替代資料庫上
 * 行為不同甚至不存在。「本機測試都過、上線才爆」多半就是這樣來的。
 *
 * <p><strong>刻意不用 {@code @Testcontainers} + {@code @Container}</strong>：
 * 那組註解會以「測試類別」為單位管理生命週期。當容器宣告在共用的抽象基底類別上時，
 * 第一個測試類別跑完就會把它停掉，後續類別拿到的是已死的容器，症狀是
 * {@code HikariPool - Connection is not available (total=0)} —— 看起來像連線池設定問題，
 * 其實是容器已經關了。
 *
 * <p>改用 singleton container：整個 JVM 只啟動一次，由 Testcontainers 的 Ryuk
 * 在 JVM 結束時回收。
 *
 * <p>因為所有整合測試類別共用同一個資料庫，每個測試開始前由
 * {@link #truncateApplicationTables()} 清空全部應用資料表，見該方法的說明。
 */
@SpringBootTest
@ActiveProfiles("test")
public abstract class PostgresIntegrationTest {

    @ServiceConnection
    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:18-alpine")
                    .withDatabaseName("notifyline")
                    .withUsername("notifyline")
                    .withPassword("test-only");

    static {
        POSTGRES.start();
    }

    @Autowired
    private JdbcTemplate integrationTestJdbc;

    /**
     * 每個測試開始前清空所有應用資料表（保留 {@code flyway_schema_history}），
     * 讓每個測試都從空資料庫開始，與測試類別的執行順序無關。
     *
     * <p>以前靠各測試類別自己 {@code clientRepository.deleteAll()}，但只要前一個類別
     * 留下參照 client 的 {@code notification}，下一個類別一開始就撞
     * {@code notification_client_id_fkey}。failsafe 的類別順序取決於檔案系統，
     * 本機全過，CI 的 runner 上 {@code DeliveryDispatchIT} 排在
     * {@code RateLimitFilterIT}、{@code HmacAuthFilterIT} 前面，就有 22 個錯誤。
     *
     * <p>同一個 {@code TRUNCATE} 列出全部資料表，表與表之間的外鍵由 PostgreSQL
     * 一起處理，不需要 {@code CASCADE}，也不需要手動維護刪除順序；之後新增的資料表
     * 會自動納入。父類別的 {@code @BeforeEach} 先於子類別執行，所以子類別的
     * 準備步驟看到的一定是空資料庫，子類別不需要也不應該再自己清表。
     *
     * <p>{@code RESTART IDENTITY} 讓序號也歸零，每個測試拿到的 id 與前面跑過幾個測試無關。
     */
    @BeforeEach
    final void truncateApplicationTables() {
        String tables = integrationTestJdbc.queryForObject("""
                SELECT string_agg(format('%I.%I', schemaname, tablename), ', ' ORDER BY tablename)
                FROM pg_tables
                WHERE schemaname = current_schema()
                  AND tablename <> 'flyway_schema_history'
                """, String.class);
        if (tables != null) {
            integrationTestJdbc.execute("TRUNCATE TABLE " + tables + " RESTART IDENTITY");
        }
    }
}
