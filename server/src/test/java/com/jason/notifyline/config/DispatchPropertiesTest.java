package com.jason.notifyline.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 重試時間窗的正式預設值。
 *
 * <p>這組數字決定「LINE 或對外網路斷多久，通知就永久失敗」。原本合計只有 15 秒，
 * 而失敗的通知沒有任何機制會補送，所以這裡把 {@code application.yml} 實際綁出來的
 * 結果鎖住，不是只測程式裡的預設常數。
 */
@DisplayName("派送重試時間窗的設定")
class DispatchPropertiesTest {

    @EnableConfigurationProperties(DispatchProperties.class)
    static class Config {
    }

    // 載入真正的 application.yml；只綁 app.dispatch，不會碰到沒有預設值的資料庫設定
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class);

    @Test
    @DisplayName("沒設定：application.yml 的預設是 10 秒、1、5、15、30 分鐘，撐得過幾十分鐘的故障")
    void defaultCoversMinutesLongOutages() {
        runner.run(ctx -> {
            var backoff = ctx.getBean(DispatchProperties.class).retryBackoff();

            assertThat(backoff).isEqualTo(DispatchProperties.DEFAULT_RETRY_BACKOFF);
            assertThat(backoff).containsExactly(
                    Duration.ofSeconds(10), Duration.ofMinutes(1), Duration.ofMinutes(5),
                    Duration.ofMinutes(15), Duration.ofMinutes(30));
            assertThat(backoff.stream().reduce(Duration.ZERO, Duration::plus))
                    .isGreaterThan(Duration.ofMinutes(30))
                    // LINE 只在首次請求後 24 小時內認得同一把 retry key
                    .isLessThan(Duration.ofHours(24));
        });
    }

    @Test
    @DisplayName("APP_DISPATCH_RETRY_BACKOFF 用逗號分隔，個數與長度都可以調")
    void environmentVariableOverrides() {
        runner.withSystemProperties("APP_DISPATCH_RETRY_BACKOFF=PT1S,PT2M")
                .run(ctx -> assertThat(ctx.getBean(DispatchProperties.class).retryBackoff())
                        .containsExactly(Duration.ofSeconds(1), Duration.ofMinutes(2)));
    }

    @Test
    @DisplayName("變數留空不會變成「完全不重試」，而是回到預設值")
    void blankFallsBackToDefault() {
        runner.withSystemProperties("APP_DISPATCH_RETRY_BACKOFF=")
                .run(ctx -> assertThat(ctx.getBean(DispatchProperties.class).retryBackoff())
                        .isEqualTo(DispatchProperties.DEFAULT_RETRY_BACKOFF));
    }

    @Test
    @DisplayName("負的時間：拒絕啟動")
    void negativeDurationFailsFast() {
        runner.withSystemProperties("APP_DISPATCH_RETRY_BACKOFF=PT10S,-PT1M")
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
