package io.github.pinpols.batch.console.domain.rbac.support;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.github.pinpols.batch.common.redis.BatchRedisKeys;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;

/**
 * 一次性认证挑战存储（用于 MFA 登录挑战、Passkey 注册/登录挑战）。
 *
 * <p>严格绑定挑战用途（{@link Purpose}）、账号、租户与短时窗口（默认 5 分钟），消费采用原子删除防止重放与跨流程复用。
 */
@Service
public class ConsoleAuthChallengeStore {

    public static final Duration DEFAULT_TTL = Duration.ofMinutes(5);
    private static final String REDIS_PREFIX = BatchRedisKeys.CONSOLE_AUTH_CHALLENGE_PREFIX;

    public enum Purpose {
        MFA_LOGIN,
        PASSKEY_REGISTER,
        PASSKEY_LOGIN
    }

    public record StoredChallenge(
            String challengeId,
            Purpose purpose,
            String challengeValue,
            String username,
            String tenantId,
            Long accountId,
            String userHandle,
            Instant expiresAt) {}

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final Cache<String, StoredChallenge> localCache = Caffeine.newBuilder()
            .expireAfterWrite(DEFAULT_TTL)
            .maximumSize(50_000)
            .build();

    @Autowired
    public ConsoleAuthChallengeStore(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this.redisTemplateProvider = redisTemplateProvider;
    }

    /** 非 Spring 单测构造器（纯内存原子消费）。 */
    public ConsoleAuthChallengeStore() {
        this(null);
    }

    public StoredChallenge create(
            Purpose purpose,
            String challengeValue,
            String username,
            String tenantId,
            Long accountId,
            String userHandle) {
        String id = UUID.randomUUID().toString();
        Instant expiresAt = BatchDateTimeSupport.utcNow().plus(DEFAULT_TTL);
        StoredChallenge record =
                new StoredChallenge(id, purpose, challengeValue, username, tenantId, accountId, userHandle, expiresAt);
        StringRedisTemplate redis = redisTemplateProvider == null ? null : redisTemplateProvider.getIfAvailable();
        if (redis != null) {
            redis.opsForValue().set(REDIS_PREFIX + id, JsonUtils.toJson(record), DEFAULT_TTL);
        } else {
            localCache.put(id, record);
        }
        return record;
    }

    /** 原子消费指定用途的挑战；挑战不存在、已消费、用途不匹配或已过期一律返回空。 */
    public Optional<StoredChallenge> consume(String challengeId, Purpose expectedPurpose) {
        if (!EmptyValues.hasText(challengeId) || expectedPurpose == null) {
            return Optional.empty();
        }
        StoredChallenge found;
        StringRedisTemplate redis = redisTemplateProvider == null ? null : redisTemplateProvider.getIfAvailable();
        if (redis != null) {
            String raw = redis.opsForValue().getAndDelete(REDIS_PREFIX + challengeId.trim());
            found = EmptyValues.hasText(raw) ? JsonUtils.fromJson(raw, StoredChallenge.class) : null;
        } else {
            found = localCache.asMap().remove(challengeId.trim());
        }
        if (found == null || found.purpose() != expectedPurpose) {
            return Optional.empty();
        }
        if (found.expiresAt() == null || BatchDateTimeSupport.utcNow().isAfter(found.expiresAt())) {
            return Optional.empty();
        }
        return Optional.of(found);
    }
}
