package io.github.pinpols.batch.testing;

import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import lombok.Getter;

/** 集成测试默认使用的 RustFS 1.1.0 S3 兼容测试容器封装；通用入口请使用 {@link TestObjectStoreEndpoint}。 */
public final class RustFsObjectStoreContainer extends GenericContainer<RustFsObjectStoreContainer>
        implements TestObjectStoreEndpoint {

    private static final int S3_API_PORT = 9000;
    private static final int CONSOLE_PORT = 9001;
    private static final DockerImageName IMAGE = DockerImageName.parse(TestContainerImages.RUSTFS);

    @Getter
    private final String accessKey;

    @Getter
    private final String secretKey;

    @Getter
    private final String defaultBucket;

    public RustFsObjectStoreContainer() {
        this("rustfsadmin", "rustfsadmin123", "batch-test");
    }

    public RustFsObjectStoreContainer(String accessKey, String secretKey, String defaultBucket) {
        super(IMAGE);
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.defaultBucket = defaultBucket;
        withEnv("LANG", TestContainerImages.UTF8_LOCALE);
        withEnv("LC_ALL", TestContainerImages.UTF8_LOCALE);
        TestContainerLabels.markOwned(this);
        withExposedPorts(S3_API_PORT, CONSOLE_PORT);
        withEnv("RUSTFS_ACCESS_KEY", accessKey);
        withEnv("RUSTFS_SECRET_KEY", secretKey);
        withCommand("/data");
        waitingFor(Wait.forHttp("/health")
                .forPort(S3_API_PORT)
                .forStatusCode(200)
                .withStartupTimeout(Duration.ofMinutes(2)));
    }

    @Override
    public void start() {
        super.start();
        ensureBucketExists(defaultBucket);
    }

    @Override
    public String getEndpoint() {
        return "http://" + getHost() + ":" + getMappedPort(S3_API_PORT);
    }

    @Override
    public final boolean equals(Object other) {
        return super.equals(other);
    }

    @Override
    public final int hashCode() {
        return super.hashCode();
    }
}
