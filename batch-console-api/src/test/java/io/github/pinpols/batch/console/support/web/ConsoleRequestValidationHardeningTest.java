package io.github.pinpols.batch.console.support.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.observability.web.ConsoleReportExcelController;
import io.github.pinpols.batch.console.domain.ops.web.ConsoleAtomicTaskConfigController;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleLoginRequest;
import io.github.pinpols.batch.console.domain.rbac.web.ConsoleAuthController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

@DisplayName("Console 入口校验加固：补齐缺失 @Valid 与请求体基础边界约束")
class ConsoleRequestValidationHardeningTest {

    @Test
    @DisplayName("AtomicTaskConfig CreateRequest 拒绝空白必填字段、null 参数和超长名称")
    void shouldEnforceBounds_whenAtomicTaskConfigCreateRequestInvalid() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            ConsoleAtomicTaskConfigController.CreateRequest valid = new ConsoleAtomicTaskConfigController.CreateRequest(
                    "ta", "sql", "demo-sql", Map.of("sql", "SELECT 1"));
            assertThat(validator.validate(valid)).isEmpty();

            ConsoleAtomicTaskConfigController.CreateRequest invalid =
                    new ConsoleAtomicTaskConfigController.CreateRequest("t".repeat(65), " ", "n".repeat(129), null);
            Set<ConstraintViolation<ConsoleAtomicTaskConfigController.CreateRequest>> violations =
                    validator.validate(invalid);
            assertThat(violations).hasSize(4);
        }
    }

    @Test
    @DisplayName("ConsoleLoginRequest 兼容明文/密文双形态并拦截超长字段")
    void shouldAllowDualModesAndRejectOversizedFields_whenLoginRequestValidated() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            ConsoleLoginRequest plaintext = new ConsoleLoginRequest();
            plaintext.setUsername("admin");
            plaintext.setPassword("secret");
            assertThat(validator.validate(plaintext)).isEmpty();

            ConsoleLoginRequest encrypted = new ConsoleLoginRequest();
            encrypted.setEncryptedKey("k".repeat(344));
            encrypted.setIv("i".repeat(24));
            encrypted.setCiphertext("c".repeat(256));
            assertThat(validator.validate(encrypted)).isEmpty();

            ConsoleLoginRequest oversized = new ConsoleLoginRequest();
            oversized.setUsername("u".repeat(129));
            oversized.setCiphertext("c".repeat(8193));
            assertThat(validator.validate(oversized)).hasSize(2);
        }
    }

    @Test
    @DisplayName("加固后的写接口与导出查询接口参数均声明 @Valid")
    void shouldDeclareValid_whenInspectingHardenedControllerEndpoints() throws NoSuchMethodException {
        Method atomicCreate = ConsoleAtomicTaskConfigController.class.getMethod(
                "create", ConsoleAtomicTaskConfigController.CreateRequest.class);
        assertThat(atomicCreate.getParameters()[0].isAnnotationPresent(Valid.class))
                .isTrue();

        Method authLogin = ConsoleAuthController.class.getMethod(
                "login", ConsoleLoginRequest.class, HttpServletRequest.class, HttpServletResponse.class);
        assertThat(authLogin.getParameters()[0].isAnnotationPresent(Valid.class))
                .isTrue();

        for (String methodName : Set.of("configReleases", "secrets", "configChangeLogs")) {
            Method match = Arrays.stream(ConsoleReportExcelController.class.getDeclaredMethods())
                    .filter(m -> m.getName().equals(methodName))
                    .findFirst()
                    .orElseThrow();
            assertThat(match.getParameters()[0].isAnnotationPresent(Valid.class))
                    .as("ConsoleReportExcelController#%s should declare @Valid", methodName)
                    .isTrue();
        }
    }
}
