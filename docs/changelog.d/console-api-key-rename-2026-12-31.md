## 2026-12-31 Console API Key 支持重命名

- 新增 `PATCH /api/console/api-keys/{id}` 接口，允许租户自助修改 API Key 备注名称（不影响密钥本身与权限范围，带 `apiKey.rename` 审计日志与同租户重名冲突校验），同步更新 OpenAPI、协议文档与单测。
