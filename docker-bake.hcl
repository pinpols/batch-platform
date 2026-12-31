variable "APP_IMAGE_TAG" {
  default = "local"
}

variable "APP_IMAGE_PREFIX" {
  default = "batch-"
}

variable "BUILD_REVISION" {
  default = "unknown"
}

variable "OPS_TOOLBOX_IMAGE_TAG" {
  default = "local"
}

variable "OPS_TOOLBOX_PYTHON_VERSION" {
  default = "3.12"
}

variable "OPS_TOOLBOX_POSTGRES_CLIENT_MAJOR" {
  default = "19"
}

variable "KAFKA_IMAGE_TAG" {
  default = "4.4.0"
}

// 可选逗号分隔目标平台（如 linux/amd64,linux/arm64）；留空时默认构建当前宿主机单架构，保持本地与 E2E --load 兼容。
variable "IMAGE_PLATFORMS" {
  default = ""
}

// CI overlay 可向该抽象目标注入远程缓存，本地构建不依赖 GitHub Actions 环境。
target "_cache" {}

target "_platform" {
  platforms = IMAGE_PLATFORMS != "" ? split(",", IMAGE_PLATFORMS) : []
}

target "_app" {
  inherits   = ["_cache", "_platform"]
  context    = "."
  dockerfile = "deploy/docker/Dockerfile.app"
  args = {
    BUILD_MODE     = "all"
    BUILD_REVISION = BUILD_REVISION
    BUILD_VERSION  = APP_IMAGE_TAG
  }
}

target "console-api" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-console-api"
  }
  tags = ["${APP_IMAGE_PREFIX}console-api:${APP_IMAGE_TAG}"]
}

target "trigger" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-trigger"
  }
  tags = ["${APP_IMAGE_PREFIX}trigger:${APP_IMAGE_TAG}"]
}

target "orchestrator" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-orchestrator"
  }
  tags = ["${APP_IMAGE_PREFIX}orchestrator:${APP_IMAGE_TAG}"]
}

target "worker-import" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-worker-import"
  }
  tags = ["${APP_IMAGE_PREFIX}worker-import:${APP_IMAGE_TAG}"]
}

target "worker-export" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-worker-export"
  }
  tags = ["${APP_IMAGE_PREFIX}worker-export:${APP_IMAGE_TAG}"]
}

target "worker-process" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-worker-process"
  }
  tags = ["${APP_IMAGE_PREFIX}worker-process:${APP_IMAGE_TAG}"]
}

target "worker-dispatch" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-worker-dispatch"
  }
  tags = ["${APP_IMAGE_PREFIX}worker-dispatch:${APP_IMAGE_TAG}"]
}

target "worker-atomic" {
  inherits = ["_app"]
  args = {
    MODULE = "batch-worker-atomic"
  }
  tags = ["${APP_IMAGE_PREFIX}worker-atomic:${APP_IMAGE_TAG}"]
}

target "ops-toolbox" {
  inherits   = ["_platform"]
  context    = "."
  dockerfile = "deploy/docker/Dockerfile.ops-toolbox"
  args = {
    PYTHON_VERSION        = OPS_TOOLBOX_PYTHON_VERSION
    POSTGRES_CLIENT_MAJOR = OPS_TOOLBOX_POSTGRES_CLIENT_MAJOR
    KAFKA_IMAGE_TAG       = KAFKA_IMAGE_TAG
    BUILD_REVISION        = BUILD_REVISION
    BUILD_VERSION         = OPS_TOOLBOX_IMAGE_TAG
  }
  tags = ["${APP_IMAGE_PREFIX}ops-toolbox:${OPS_TOOLBOX_IMAGE_TAG}"]
}

group "default" {
  targets = [
    "console-api",
    "trigger",
    "orchestrator",
    "worker-import",
    "worker-export",
    "worker-process",
    "worker-dispatch",
    "worker-atomic",
  ]
}

group "ci" {
  targets = [
    "console-api",
    "trigger",
    "orchestrator",
    "worker-import",
    "worker-export",
    "worker-process",
    "worker-dispatch",
    "worker-atomic",
    "ops-toolbox",
  ]
}

group "tools" {
  targets = [
    "ops-toolbox",
  ]
}
