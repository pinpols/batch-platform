package io.github.pinpols.batch.console.domain.notification.service;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.notification.entity.WebhookSubscriptionEntity;
import io.github.pinpols.batch.console.support.CallbackUrlValidator;

/**
 * WEBHOOK 渠道的 {@link NotificationSender} SPI 实现，将 WEBHOOK 统一纳入 {@link NotificationSenderRegistry}，
 * 消除上层分发与测试发送链路中对 WEBHOOK 的特例分支。
 *
 * <p>底层仍复用 {@link WebhookDispatcher#attemptDelivery}（自带 SSRF DNS pin、超时、HMAC 签名）；
 * 保存前通过 {@link #validateConfig(String)} 校验 JSON 合法性及 {@link CallbackUrlValidator} 字面量 IP SSRF 防护。
 */
@Component
public class WebhookNotificationSender implements NotificationSender {

    public static final String CHANNEL_TYPE = "WEBHOOK";

    private final WebhookDispatcher webhookDispatcher;
    private final CallbackUrlValidator callbackUrlValidator;
    private final ObjectMapper objectMapper;

    public WebhookNotificationSender(
            WebhookDispatcher webhookDispatcher, CallbackUrlValidator callbackUrlValidator, ObjectMapper objectMapper) {
        this.webhookDispatcher = webhookDispatcher;
        this.callbackUrlValidator = callbackUrlValidator;
        this.objectMapper = objectMapper;
    }

    @Override
    public String channelType() {
        return CHANNEL_TYPE;
    }

    @Override
    public void validateConfig(String configJson) {
        if (EmptyValues.isBlank(configJson)) {
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(configJson);
        } catch (JsonProcessingException ex) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "webhook config_json must be valid JSON object");
        }
        if (root == null || !root.isObject()) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "webhook config_json must be a JSON object");
        }
        JsonNode urlNode = root.get("url");
        if (urlNode != null && !urlNode.isNull()) {
            String url = urlNode.asText();
            if (EmptyValues.isNotBlank(url)) {
                callbackUrlValidator.validate(url);
            }
        }
    }

    @Override
    public WebhookDeliveryResult send(NotificationMessage message) {
        String url = WebhookDeliverySupport.configText(message.configJson(), "url", WebhookNotificationSender.class);
        if (EmptyValues.isBlank(url)) {
            return WebhookDeliveryResult.failure(null, "webhook channel missing config url");
        }
        String secret =
                WebhookDeliverySupport.configText(message.configJson(), "secret", WebhookNotificationSender.class);
        WebhookSubscriptionEntity synthetic = new WebhookSubscriptionEntity();
        synthetic.setTenantId(message.tenantId());
        synthetic.setName(message.channelCode());
        synthetic.setCallbackUrl(url);
        synthetic.setSecret(secret);
        synthetic.setEnabled(Boolean.TRUE);
        return webhookDispatcher.attemptDelivery(synthetic, message.payload(), message.payloadJson());
    }
}
