package io.github.pinpols.batch.console.domain.notification.service;

/**
 * 通知渠道发送 SPI（可插拔，开闭原则）。新增渠道 = 新增一个本接口实现，不动分发编排与渠道白名单。
 *
 * <p>覆盖全部通知渠道（WEBHOOK / DINGTALK / WECOM 企业微信 / SLACK / EMAIL / SMS 及后续扩展渠道），由
 * {@link NotificationSenderRegistry} 按 channelType 统一路由。
 *
 * <p>实现要求：无状态、线程安全（单例 bean，并发分发共享）；所有投递失败折叠成 {@link WebhookDeliveryResult#failure}
 * 而非抛异常，便于上层统一重试；配置校验在保存渠道前经 {@link #validateConfig(String)} 快速失败。
 */
public interface NotificationSender {

    /** 唯一渠道类型键（例如 {@code WEBHOOK} / {@code EMAIL} / {@code SMS} / {@code FEISHU}）。 */
    String channelType();

    /** 是否处理该 channelType；保留为调用端便利方法，注册表以 {@link #channelType()} 做唯一性校验。 */
    default boolean supports(String candidate) {
        return candidate != null && channelType().equalsIgnoreCase(candidate);
    }

    /**
     * 保存/更新渠道前的配置校验钩子。配置无效时抛出 {@code BizException(ResultCode.INVALID_ARGUMENT, ...)}，
     * 避免字段名拼错或格式非法直到告警触发才暴露。空/空白配置默认放行以兼容草稿与历史调用方。
     */
    default void validateConfig(String configJson) {}

    /** 同步投递一条消息，返回结构化结果（不抛异常）。 */
    WebhookDeliveryResult send(NotificationMessage message);
}
