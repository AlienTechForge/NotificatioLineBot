package com.jason.notifyline.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * 派送器設定。見 {@code Docs/plan/07-非同步與可靠性設計.md} §5。
 *
 * @param enabled      關掉後<strong>完全不會自動送出</strong>：排程輪詢與受理後的
 *                     即時派送都停用。給整合測試用，正式環境不要關
 * @param pollInterval 取件間隔，也就是最壞情況的排隊延遲
 * @param batchLimit   單輪取件上限
 * @param lease        租約長度。取件後把 {@code next_attempt_at} 推到這麼久之後
 * @param retryBackoff 暫時性失敗後，每次重試前要等多久，依序使用；用完還是失敗才標
 *                     {@code FAILED}，所以嘗試次數上限是個數加一。沒設定或空白用預設值。
 *                     總和要遠小於 24 小時：LINE 只在這段時間內認得同一把 retry key
 */
@ConfigurationProperties(prefix = "app.dispatch")
public record DispatchProperties(Boolean enabled, Duration pollInterval,
                                 int batchLimit, Duration lease, List<Duration> retryBackoff) {

    /**
     * 合計約 51 分鐘。原本是 1、2、4、8 秒：LINE 或對外網路斷不到一分鐘，
     * 通知就永久 {@code FAILED}，而且沒有任何機制會補送。
     */
    static final List<Duration> DEFAULT_RETRY_BACKOFF = List.of(
            Duration.ofSeconds(10), Duration.ofMinutes(1), Duration.ofMinutes(5),
            Duration.ofMinutes(15), Duration.ofMinutes(30));

    public DispatchProperties {
        enabled = enabled == null || enabled;
        pollInterval = pollInterval == null ? Duration.ofSeconds(10) : pollInterval;
        batchLimit = batchLimit <= 0 ? 10 : batchLimit;
        lease = lease == null ? Duration.ofMinutes(2) : lease;
        retryBackoff = retryBackoff == null || retryBackoff.isEmpty()
                ? DEFAULT_RETRY_BACKOFF : List.copyOf(retryBackoff);
        if (retryBackoff.stream().anyMatch(Duration::isNegative)) {
            throw new IllegalArgumentException("app.dispatch.retry-backoff 不可以有負的時間");
        }
    }

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }
}
