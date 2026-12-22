package com.jason.notifyline.support;

import com.jason.notifyline.client.ClientRepository;
import com.jason.notifyline.client.ClientService;
import com.jason.notifyline.monitor.ApiMonitorScheduler;
import com.jason.notifyline.notification.dispatch.DeliveryScheduler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 鎖住 {@code test} profile 本身的隔離：不連外、背景排程不搶資料、每個測試從同樣的狀態開始。
 * 刻意不覆寫任何屬性，驗的就是其他整合測試預設拿到的環境。
 */
@DisplayName("測試環境隔離（整合）")
class TestIsolationIT extends PostgresIntegrationTest {

    @Autowired
    private ApplicationContext context;
    @Autowired
    private Environment environment;
    @Autowired
    private List<ScheduledTaskHolder> taskHolders;
    @Autowired
    private ClientService clientService;
    @Autowired
    private ClientRepository clientRepository;

    @Test
    @DisplayName("派送與監控的輪詢不存在")
    void pollersAreAbsent() {
        assertThat(context.getBeanProvider(DeliveryScheduler.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(ApiMonitorScheduler.class).getIfAvailable()).isNull();
    }

    @Test
    @DisplayName("已註冊的排程恰好是這三個。新增 @Scheduled 時，先決定它在測試中要不要跑，再更新清單")
    void scheduledTaskInventory() {
        assertThat(taskHolders.stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(Object::toString))
                .containsExactlyInAnyOrder(
                        "com.jason.notifyline.auth.NonceStore.purgeExpired",
                        "com.jason.notifyline.webhook.WebhookEventGuard.purgeExpired",
                        "com.jason.notifyline.monitor.ApiMonitorSweeper.sweep");
    }

    @ParameterizedTest
    @ValueSource(strings = {"line.bot.api-end-point", "app.line.api-base-url"})
    @DisplayName("LINE 的兩個位址都指向本機，測試不會打到真實的 LINE")
    void lineEndpointsAreLoopback(String property) {
        assertThat(URI.create(environment.getRequiredProperty(property)).getHost())
                .isIn("127.0.0.1", "localhost");
    }

    @RepeatedTest(2)
    @DisplayName("每個測試新增的第一筆 client 都是同一個 id：資料與序號都已重置")
    void identityRestartsForEveryTest() {
        String clientId = clientService.create(
                ClientService.CreateClientCommand.forService("svc", null)).clientId();

        assertThat(clientRepository.count()).isEqualTo(1);
        assertThat(clientRepository.findByClientId(clientId).orElseThrow().getId()).isEqualTo(1L);
    }
}
