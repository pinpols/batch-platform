// GitHub Actions BuildKit 远程缓存。scope 按 Java 镜像组共享，保留所有中间层以复用 Maven 依赖和 builder。
target "_cache" {
  cache-from = ["type=gha,scope=batch-java-images"]
  cache-to   = ["type=gha,scope=batch-java-images,mode=max"]
  args = {
    // GitHub Runner 直连 Maven Central，避免本地开发镜像的区域镜像 502 影响 CI。
    MAVEN_SETTINGS_FILE = "deploy/docker/settings-ci.xml"
    // GitHub Actions runner 位于 Azure 网络；阿里云镜像在 CI 曾卡住 apt-get update 超过 30 分钟。
    // azure.archive.ubuntu.com 仅托管 /ubuntu（amd64），arm64 需独立指向官方 HTTPS ports.ubuntu.com。
    APT_MIRROR       = "https://azure.archive.ubuntu.com"
    APT_PORTS_MIRROR = "https://ports.ubuntu.com"
  }
}

target "ops-toolbox" {
  cache-from = ["type=gha,scope=batch-ops-toolbox"]
  cache-to   = ["type=gha,scope=batch-ops-toolbox,mode=max"]
}
