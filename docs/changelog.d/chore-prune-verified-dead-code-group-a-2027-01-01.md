### Removed

- 清理经全仓反证确认零引用、零 Spring 装配的 17 个冗余文件（共移除 1,372 行死代码），并同步清理 2 条已失效的 Sonar 豁免与抑制基线记录：
  - 死 Excel 导入栈：`ConsoleSingleSheetExcelImportSupport`、`ExcelMapRowReader`、`WorkflowExcelKeys`、`WorkflowExcelTextUtils`、`WorkflowNodeStartEndCodeRule`（及自测）
  - 死响应读取器家族：`ConsoleResponseFieldReader`、`ResponseFieldReader`、`OpsResponseFieldReader`、`ObservabilityResponseFieldReader`
  - 孤儿注解/接口/DTO：`ValidTableName`、`ConsoleAiBudgetGatePort`、`ConsoleAiModelExecutionPort`、`ConsoleAiShareUseCase`、`ConsoleUserRecoveryCodeEntity`、`ConsoleCalendarHolidayResponse`、`PipelineStepDefinitionParam`
