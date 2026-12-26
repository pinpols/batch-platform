package io.github.pinpols.batch.console.domain.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.notification.entity.WebhookSubscriptionEntity;
import io.github.pinpols.batch.console.support.CallbackUrlValidator;

@DisplayName("WEBHOOK 通知 SPI 发送器: 统一注册表投递与存前配置校验")
class WebhookNotificationSenderTest {

    private WebhookDispatcher webhookDispatcher;
    private CallbackUrlValidator callbackUrlValidator;
    private WebhookNotificationSender sender;

    @BeforeEach
    void setUp() {
        webhookDispatcher = mock(WebhookDispatcher.class);
        callbackUrlValidator = mock(CallbackUrlValidator.class);
        sender = new WebhookNotificationSender(webhookDispatcher, callbackUrlValidator, new ObjectMapper());
    }

    @Test
    @DisplayName("正常配置委托 WebhookDispatcher 投递并携带密钥")
    void shouldDelegateSendToWebhookDispatcherWithSecret() {
        WebhookEventPayload payload = new WebhookEventPayload("t-1", "JOB_FAILED", "job", "1", Instant.now(), Map.of());
        NotificationMessage message = new NotificationMessage(
                "t-1",
                "hook-1",
                "WEBHOOK",
                "{\"url\":\"https://example.com/hook\",\"secret\":\"s3cr3t\"}",
                payload,
                "{}");
        when(webhookDispatcher.attemptDelivery(any(), eq(payload), eq("{}"))).thenReturn(WebhookDeliveryResult.ok());

        WebhookDeliveryResult result = sender.send(message);

        assertThat(result.success()).isTrue();
        ArgumentCaptor<WebhookSubscriptionEntity> captor = ArgumentCaptor.forClass(WebhookSubscriptionEntity.class);
        verify(webhookDispatcher).attemptDelivery(captor.capture(), eq(payload), eq("{}"));
        assertThat(captor.getValue().getCallbackUrl()).isEqualTo("https://example.com/hook");
        assertThat(captor.getValue().getSecret()).isEqualTo("s3cr3t");
    }

    @Test
    @DisplayName("缺少 url 时返回显式失败而不抛异常")
    void shouldReturnFailureWhenUrlMissing() {
        WebhookEventPayload payload = new WebhookEventPayload("t-1", "JOB_FAILED", "job", "1", Instant.now(), Map.of());
        NotificationMessage message = new NotificationMessage("t-1", "hook-1", "WEBHOOK", "{}", payload, "{}");

        WebhookDeliveryResult result = sender.send(message);

        assertThat(result.success()).isFalse();
        assertThat(result.errorSummary()).contains("missing config url");
    }

    @Test
    @DisplayName("存前校验拒绝非法 JSON 与内网 SSRF 地址")
    void shouldRejectMalformedJsonAndBlockedUrlOnValidateConfig() {
        assertThatThrownBy(() -> sender.validateConfig("{bad-json"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.INVALID_ARGUMENT);

        doThrow(BizException.of(ResultCode.INVALID_ARGUMENT, "blocked"))
                .when(callbackUrlValidator)
                .validate("http://169.254.169.254/latest");
        assertThatThrownBy(() -> sender.validateConfig("{\"url\":\"http://169.254.169.254/latest\"}"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.INVALID_ARGUMENT);
    }
}
