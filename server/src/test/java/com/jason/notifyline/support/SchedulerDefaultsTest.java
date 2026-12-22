package com.jason.notifyline.support;

import com.jason.notifyline.monitor.ApiMonitorRunner;
import com.jason.notifyline.monitor.ApiMonitorScheduler;
import com.jason.notifyline.notification.dispatch.DeliveryDispatcher;
import com.jason.notifyline.notification.dispatch.DeliveryScheduler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 正式環境的排程預設值。
 *
 * <p>{@code application-test.yml} 把兩個輪詢關掉了，所以整合測試全綠<strong>不能</strong>
 * 證明正式環境有在派送與監控。這支測試是唯一的保護，不要刪。
 */
@DisplayName("排程開關的正式預設值")
class SchedulerDefaultsTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(DeliveryDispatcher.class, () -> mock(DeliveryDispatcher.class))
            .withBean(ApiMonitorRunner.class, () -> mock(ApiMonitorRunner.class))
            .withUserConfiguration(DeliveryScheduler.class, ApiMonitorScheduler.class);

    @Test
    @DisplayName("都沒設定：派送與監控排程都在")
    void bothEnabledByDefault() {
        context.run(ctx -> assertThat(ctx)
                .hasSingleBean(DeliveryScheduler.class)
                .hasSingleBean(ApiMonitorScheduler.class));
    }

    @Test
    @DisplayName("app.dispatch.enabled=false：只關派送")
    void dispatchCanBeDisabled() {
        context.withPropertyValues("app.dispatch.enabled=false").run(ctx -> assertThat(ctx)
                .doesNotHaveBean(DeliveryScheduler.class)
                .hasSingleBean(ApiMonitorScheduler.class));
    }

    @Test
    @DisplayName("app.monitor.enabled=false：只關監控")
    void monitorCanBeDisabled() {
        context.withPropertyValues("app.monitor.enabled=false").run(ctx -> assertThat(ctx)
                .hasSingleBean(DeliveryScheduler.class)
                .doesNotHaveBean(ApiMonitorScheduler.class));
    }
}
