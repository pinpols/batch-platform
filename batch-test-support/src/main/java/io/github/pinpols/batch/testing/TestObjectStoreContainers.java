package io.github.pinpols.batch.testing;

import io.github.pinpols.batch.common.utils.EmptyValues;

/** S3 兼容对象存储测试端点统一工厂，避免测试直接绑定具体实现。 */
public final class TestObjectStoreContainers {

    private TestObjectStoreContainers() {}

    /** 创建默认自建 S3 兼容测试容器（RustFS 1.1.0）。 */
    public static RustFsObjectStoreContainer create() {
        return new RustFsObjectStoreContainer();
    }

    /** {@link #create()} 语义别名。 */
    public static RustFsObjectStoreContainer createRustFs() {
        return create();
    }

    static TestObjectStoreEndpoint createEndpoint() {
        String provider =
                System.getProperty("batch.test.storage.provider", "rustfs").trim();
        if ("external".equalsIgnoreCase(provider)) {
            return externalEndpoint();
        }
        if ("rustfs".equalsIgnoreCase(provider)) {
            return create();
        }
        throw new IllegalArgumentException(
                "unsupported batch.test.storage.provider: " + provider + " (supported: rustfs, external)");
    }

    private static TestObjectStoreEndpoint externalEndpoint() {
        return new ExternalObjectStoreEndpoint(
                requiredProperty("batch.test.storage.endpoint"),
                requiredProperty("batch.test.storage.access-key"),
                requiredProperty("batch.test.storage.secret-key"),
                System.getProperty("batch.test.storage.bucket", "batch-test"),
                System.getProperty("batch.test.storage.region", "us-east-1"),
                Boolean.parseBoolean(System.getProperty("batch.test.storage.path-style-enabled", "true")));
    }

    private static String requiredProperty(String name) {
        String value = System.getProperty(name);
        if (EmptyValues.isBlank(value)) {
            throw new IllegalArgumentException("required system property is not set: " + name);
        }
        return value.trim();
    }

    private record ExternalObjectStoreEndpoint(
            String endpoint,
            String accessKey,
            String secretKey,
            String defaultBucket,
            String region,
            boolean pathStyleEnabled)
            implements TestObjectStoreEndpoint {

        @Override
        public String getEndpoint() {
            return endpoint;
        }

        @Override
        public String getAccessKey() {
            return accessKey;
        }

        @Override
        public String getSecretKey() {
            return secretKey;
        }

        @Override
        public String getDefaultBucket() {
            return defaultBucket;
        }

        @Override
        public String getRegion() {
            return region;
        }

        @Override
        public boolean isPathStyleEnabled() {
            return pathStyleEnabled;
        }
    }
}
