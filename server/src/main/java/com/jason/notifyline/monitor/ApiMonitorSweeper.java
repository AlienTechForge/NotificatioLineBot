package com.jason.notifyline.monitor;

import com.jason.notifyline.monitor.domain.ApiMonitorRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * {@code api_monitor_run} 的保留期清理。見 {@code Docs/plan/11-API監控輪詢設計.md} §9
 * （{@code run-retention} 預設 14 天）。bulk delete 走 repository 上的
 * {@code @Modifying @Query deleteByXBefore(Instant)}，不逐筆撈出來刪。
 *
 * <p>刻意不清 {@code api_monitor_seen_item}：那張表是 {@code NEW_ITEMS} 判斷「看過沒有」的
 * 依據，而它只記第一次看到的時間。照時間刪，會讓還在來源清單上的舊項目被當成新項目
 * 再通知一次。監控被刪除時，外鍵的 {@code ON DELETE CASCADE} 會一併清掉它的項目。
 */
@Component
public class ApiMonitorSweeper {

    private static final Logger log = LoggerFactory.getLogger(ApiMonitorSweeper.class);

    private final ApiMonitorRunRepository runs;
    private final MonitorProperties properties;
    private final Clock clock;

    public ApiMonitorSweeper(ApiMonitorRunRepository runs,
                             MonitorProperties properties,
                             Clock clock) {
        this.runs = runs;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 多實例注意：這個排程在多實例下會重複執行，理由與取捨照
     * {@code WebhookEventGuard.purgeExpired} 的註解——重複刪除是冪等的，只是浪費
     * 資源，加第二個實例前需導入 ShedLock。
     *
     * <p>交易開在 repository 方法上，不要改成在這個類別另開一個 {@code @Transactional}
     * 方法給自己呼叫：同類別內的呼叫不經過 Spring 代理，交易不會生效。
     */
    @Scheduled(cron = "0 20 3 * * *")
    public void sweep() {
        try {
            int deleted = runs.deleteByStartedAtBefore(clock.instant().minus(properties.runRetention()));
            if (deleted > 0) {
                log.info("監控保留期清理完成：api_monitor_run={} 筆", deleted);
            }
        } catch (Exception e) {
            // 排程方法拋例外會讓 Spring 停掉後續執行——保留期清理就會靜悄悄永久停擺，
            // 資料表只增不減。理由與寫法同 ApiMonitorScheduler.poll。
            log.error("監控保留期清理失敗，下一輪會再試", e);
        }
    }
}
