### Fixed
- `scripts/local/replay-forensic-bundle.sh`: ensure at least one status poll executes before checking timeout deadline, eliminating the 1-second boundary race in `test_forensic_replay_failures.py` (`BUG-01`).
- `examples/task-spi-plugin/*`: align in-host SPI example Maven compiler release to Java 25 to match `batch-common` bytecode (`BUG-03`).
- `batch-worker` / `batch-orchestrator` / `batch-console-api`: resolve all 7 SpotBugs NPE findings across `ComputeStep`, `ImportRecordGovernanceService`, `FixedWidthMappingValidation`, `DefaultTenantConfigPackageExcelService`, `ChildJobLaunchSupport`, and `DefaultLaunchService` (`GOV-CI-05`).

### Changed
- `examples/self-hosted-sdk/sample-tenant-worker-java*`: align `lz4-java` to `1.17.1` and Spring Boot starter parent to `4.2.1` (`GOV-03`).
- `deploy/ha/10-postgres-zalando.yaml`, `deploy/ha/20-kafka-strimzi.yaml`, `docs/runbook/ha-readiness.md`: document explicit K8s operator version-policy ceilings relative to local PostgreSQL 19.0 / Kafka 4.4.0 baselines (`GOV-01`).
- `docs/governance/soft-gates.json`, `pom.xml`, `.github/workflows/sdk-release-validation.yml`, `.github/workflows/strict-verify.yml`: promote all 3 registered soft gates (`SDK_SUPPLY_CHAIN_REPORT`, `SPOTBUGS_NPE_REPORT`, `STRICT_VERIFY_LIVE`) to enforced mode (`GOV-CI-05`).
