package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleLoginHistoryItemResponse;
import io.github.pinpols.batch.console.domain.audit.mapper.OperationAuditMapper;
import io.github.pinpols.batch.console.support.web.ConsoleClientDeviceSupport;

/** 查询当前用户本人的近期认证活动（封装对审计表 Mapper 的访问，遵守分层与限界上下文边界）。 */
@Service
@RequiredArgsConstructor
public class ConsoleLoginHistoryService {

    private static final int DEFAULT_HISTORY_LIMIT = 10;

    private final OperationAuditMapper operationAuditMapper;

    public List<ConsoleLoginHistoryItemResponse> listRecentForUser(String tenantId, String username) {
        if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(username)) {
            return List.of();
        }
        List<OperationAuditMapper.AuditRow> rows =
                operationAuditMapper.findRecentLoginEvents(tenantId, username, DEFAULT_HISTORY_LIMIT);
        return rows.stream()
                .map(row -> {
                    ConsoleClientDeviceSupport.LoginClientMetadata clientMeta =
                            ConsoleClientDeviceSupport.extractLoginClientMetadata(row.paramsJson());
                    return new ConsoleLoginHistoryItemResponse(
                            row.id(),
                            row.action(),
                            row.result(),
                            row.errorCode() == null ? "" : row.errorCode(),
                            clientMeta.clientIp(),
                            clientMeta.deviceLabel(),
                            row.createdAt());
                })
                .toList();
    }
}
