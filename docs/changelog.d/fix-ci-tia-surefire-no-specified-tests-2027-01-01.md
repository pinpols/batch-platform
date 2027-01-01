### Fixed

- 修复 `.github/workflows/pr-gate.yml` 中 4 处 TIA 多模块 Surefire 单元测试命令缺少 `-Dsurefire.failIfNoSpecifiedTests=false` 的问题：当 TIA 仅命中多模块分片中的部分模块时，其余包含测试类的同分片模块在 Maven Surefire 3.6.1 下不再因 `No tests matching pattern` 误报失败。
