package com.jason.notifyline.notification.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("批次的重試排程")
class NotificationDeliveryTest {

    private static final Instant NOW = Instant.parse("2026-12-22T00:00:00Z");
    private static final List<Duration> BACKOFF =
            List.of(Duration.ofSeconds(10), Duration.ofMinutes(1), Duration.ofMinutes(5));

    private static NotificationDelivery delivery() {
        return new NotificationDelivery(UUID.randomUUID(), 0, List.of("U1"), UUID.randomUUID(), (short) 0, NOW);
    }

    @Test
    @DisplayName("第 n 次失敗後等清單的第 n 段再試，狀態維持 PENDING")
    void waitsTheNthBackoff() {
        NotificationDelivery delivery = delivery();

        for (int n = 1; n <= BACKOFF.size(); n++) {
            delivery.scheduleRetry("LINE_SERVER_ERROR", "unavailable", NOW, BACKOFF, 0.0);

            assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.PENDING);
            assertThat(delivery.getAttemptCount()).isEqualTo(n);
            assertThat(delivery.getNextAttemptAt()).isEqualTo(NOW.plus(BACKOFF.get(n - 1)));
        }
    }

    @Test
    @DisplayName("清單用完還是失敗才標 FAILED：嘗試次數上限是個數加一")
    void failsOnlyAfterTheListIsExhausted() {
        NotificationDelivery delivery = delivery();
        for (int n = 1; n <= BACKOFF.size(); n++) {
            delivery.scheduleRetry("LINE_IO_ERROR", "timeout", NOW, BACKOFF, 0.0);
        }
        Instant lastScheduled = delivery.getNextAttemptAt();

        delivery.scheduleRetry("LINE_IO_ERROR", "timeout", NOW, BACKOFF, 0.0);

        assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(delivery.getAttemptCount()).isEqualTo(BACKOFF.size() + 1);
        assertThat(delivery.getSentAt()).isEqualTo(NOW);
        assertThat(delivery.getNextAttemptAt()).isEqualTo(lastScheduled);
    }

    @Test
    @DisplayName("抖動依比例套在該段的等待時間上")
    void jitterScalesTheWait() {
        NotificationDelivery early = delivery();
        NotificationDelivery late = delivery();

        early.scheduleRetry("LINE_SERVER_ERROR", null, NOW, BACKOFF, -0.2);
        late.scheduleRetry("LINE_SERVER_ERROR", null, NOW, BACKOFF, 0.2);

        assertThat(early.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(8));
        assertThat(late.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(12));
    }
}
