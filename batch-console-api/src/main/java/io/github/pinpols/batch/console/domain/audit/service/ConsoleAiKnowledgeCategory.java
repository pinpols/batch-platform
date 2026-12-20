package io.github.pinpols.batch.console.domain.audit.service;

import java.util.Locale;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Console AI 内置知识库的知识分类与可见范围。
 *
 * <p>分类由每篇 {@code ai-knowledge/*.md} 的 YAML front matter {@code category} 声明；缺失或未知分类统一归入
 * {@link #UNCLASSIFIED} 并按平台级内容 fail-closed，避免新增语料未经分类即暴露给租户角色。
 *
 * <ul>
 *   <li>{@link #USAGE_GUIDE}：产品使用、状态机、错误码、常见故障与告警分诊等使用指南语料，所有获授权 AI 用户可检索。</li>
 *   <li>{@link #OPS_GOVERNANCE}：集群运维、工程治理与发布门禁等平台语料，仅平台角色（ROLE_ADMIN / ROLE_AUDITOR）可检索。</li>
 *   <li>{@link #TECHNICAL_ARCHITECTURE}：技术架构、模型链路与内部实现类语料，仅平台角色可检索。</li>
 *   <li>{@link #UNCLASSIFIED}：未声明或无法识别分类的兜底分类，按平台级内容处理。</li>
 * </ul>
 */
public enum ConsoleAiKnowledgeCategory {
    USAGE_GUIDE("usage-guide", false),
    OPS_GOVERNANCE("ops-governance", true),
    TECHNICAL_ARCHITECTURE("technical-architecture", true),
    UNCLASSIFIED("unclassified", true);

    private final String key;
    private final boolean platformOnly;

    ConsoleAiKnowledgeCategory(String key, boolean platformOnly) {
        this.key = key;
        this.platformOnly = platformOnly;
    }

    public String key() {
        return key;
    }

    /** 是否仅允许平台角色（ROLE_ADMIN / ROLE_AUDITOR）检索与读取。 */
    public boolean platformOnly() {
        return platformOnly;
    }

    /** 按 front matter 的 {@code category} 值解析分类；空白或未知值 fail-closed 为 {@link #UNCLASSIFIED}。 */
    public static ConsoleAiKnowledgeCategory fromKey(String key) {
        if (EmptyValues.isBlank(key)) {
            return UNCLASSIFIED;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        for (ConsoleAiKnowledgeCategory category : values()) {
            if (category.key.equals(normalized)) {
                return category;
            }
        }
        return UNCLASSIFIED;
    }
}
