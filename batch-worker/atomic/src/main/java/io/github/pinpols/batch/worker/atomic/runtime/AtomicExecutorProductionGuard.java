package io.github.pinpols.batch.worker.atomic.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.BatchProfileSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.atomic.config.AtomicPlatformDataSourceConfiguration;
import io.github.pinpols.batch.worker.atomic.http.HttpExecutorProperties;
import io.github.pinpols.batch.worker.atomic.shell.ShellExecutorProperties;
import io.github.pinpols.batch.worker.atomic.spark.SparkSubmitExecutorProperties;
import io.github.pinpols.batch.worker.atomic.sql.SqlExecutorProperties;
import io.github.pinpols.batch.worker.atomic.storedproc.StoredProcExecutorProperties;

/**
 * Atomic worker 启动期 fail-closed 守护:prod profile 下校验 5 类 executor 配置不能"空 = 允许全部"。
 *
 * <p>背景:Sql/StoredProc/Http/Shell/SparkSubmit executor 的安全防护链都允许"空白名单 = 放行全部"以满足 dev 开发, 但生产同样配置等于把
 * dual-use RCE 接口对内全开,与 ADR-029 atomic worker 隔离初衷背离。
 *
 * <p>触发范围:① prod-like profile(含 prod/staging/uat/preprod,以及未识别或未配置 profile 时的 fail-secure 默认); ②
 * {@code batch.worker.executors.guard.enforce-profiles} 列出的其它 profile;③ {@code
 * batch.worker.executors.guard.always-enforce=true} 任意环境强制。 <b>未触发的环境若检出"空白名单=放行全部",不再静默——降级为 WARN
 * 列出风险项</b>,让 staging/uat 运维即便没开强制 也能看到 dual-use 执行器是大开的(原先只 prod 拦、其它环境完全无声,是真实盲区)。dev/local/test
 * 默认仍放行不报错。
 *
 * <p>失败信息明确指向应配置的 yaml key,运维一眼能改。
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AtomicExecutorGuardProperties.class)
@RequiredArgsConstructor
public class AtomicExecutorProductionGuard {

    /** Atomic 进程的平台库 DataSource 主 bean 名（Spring Boot 主数据源），SQL/存储过程任务不得使用。 */
    static final String PLATFORM_DATA_SOURCE_BEAN = AtomicPlatformDataSourceConfiguration.PLATFORM_DATA_SOURCE_BEAN;

    /** Atomic 进程的所有已知平台库 DataSource bean 名（含底层 Hikari 池），SQL/存储过程任务均不得使用。 */
    static final Set<String> PLATFORM_DATA_SOURCE_BEANS =
            AtomicPlatformDataSourceConfiguration.PLATFORM_DATA_SOURCE_BEANS;

    private final Environment environment;
    private final AtomicExecutorGuardProperties guardProperties;
    private final ObjectProvider<SqlExecutorProperties> sqlProps;
    private final ObjectProvider<StoredProcExecutorProperties> storedProcProps;
    private final ObjectProvider<HttpExecutorProperties> httpProps;
    private final ObjectProvider<ShellExecutorProperties> shellProps;
    private final ObjectProvider<SparkSubmitExecutorProperties> sparkProps;
    private final ConfigurableListableBeanFactory beanFactory;

    @EventListener(ApplicationReadyEvent.class)
    public void verifyProductionFailClosed() {
        boolean enforce = isEnforcedProfile(environment.getActiveProfiles());
        List<String> violations = collectViolations();
        if (violations.isEmpty()) {
            if (enforce) {
                log.info("atomic executor production guard passed (enforced profile)");
            }
            return;
        }
        if (enforce) {
            throw new IllegalStateException(
                    "atomic worker fail-closed check failed:\n - " + String.join("\n - ", violations));
        }
        // 明确非生产环境检出空白名单 = 放行全部:不静默,WARN 暴露风险,
        // 让运维即便没开强制也能看到 dual-use 执行器是大开的。要拦截:把本 profile 加进
        // batch.worker.executors.guard.enforce-profiles,或置 always-enforce=true。
        log.warn(
                """
        Atomic dual-use executor in profile ({}) detected 'empty allowlist = allow all' without enforcement
        (accepted only in dev). For staging/uat/production-like environments, harden it:
         - {}
        """.stripTrailing(),
                Arrays.toString(environment.getActiveProfiles()),
                String.join("\n - ", violations));
    }

    /** 是否在强制拦截范围:prod profile / 配置的 enforce-profiles / always-enforce。 */
    private boolean isEnforcedProfile(String[] activeProfiles) {
        if (guardProperties.isAlwaysEnforce()) {
            return true;
        }
        if (BatchProfileSupport.isProductionProfile(environment)) {
            return true;
        }
        Set<String> enforced = new HashSet<>();
        for (String p : guardProperties.getEnforceProfiles()) {
            if (EmptyValues.isNotBlank(p)) {
                String trimmedProfile = p.trim();
                String normalizedProfile = trimmedProfile.toLowerCase(Locale.ROOT);
                enforced.add(normalizedProfile);
            }
        }
        if (EmptyValues.isEmpty(enforced) || activeProfiles == null) {
            return false;
        }
        for (String active : activeProfiles) {
            if (active != null) {
                String trimmedProfile = active.trim();
                String normalizedProfile = trimmedProfile.toLowerCase(Locale.ROOT);
                if (enforced.contains(normalizedProfile)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 包私有:供单测直接喂 mock properties 触发同样逻辑,不必拉 Spring context。 */
    List<String> collectViolations() {
        List<String> violations = new ArrayList<>();
        Set<String> platformBeans = resolvePlatformDataSourceBeans();
        auditSqlExecutor(violations, platformBeans);
        auditStoredProcExecutor(violations, platformBeans);
        auditHttpExecutor(violations);
        auditShellExecutor(violations);
        auditSparkSubmitExecutor(violations);
        return violations;
    }

    private void auditSqlExecutor(List<String> violations, Set<String> platformBeans) {
        SqlExecutorProperties sql = sqlProps.getIfAvailable();
        boolean enabledSqlHasNoDataSourceAllowlist =
                sql != null && sql.isEnabled() && EmptyValues.isEmpty(sql.getAllowedDataSourceBeans());
        if (enabledSqlHasNoDataSourceAllowlist) {
            violations.add("batch.worker.executors.sql.enabled=true 但 allowedDataSourceBeans 为空"
                    + " — prod profile 必须显式配 batch.worker.executors.sql.allowed-data-source-beans"
                    + " 列出可用 DataSource bean 名(防业务方借 parameters.dataSourceBean 切到任意高权限连接)");
        }
        if (sql != null && sql.isEnabled()) {
            addBusinessDataSourceViolations(
                    violations, "sql", sql.getDataSourceBeanName(), sql.getAllowedDataSourceBeans(), platformBeans);
        }
    }

    private void auditStoredProcExecutor(List<String> violations, Set<String> platformBeans) {
        StoredProcExecutorProperties sp = storedProcProps.getIfAvailable();
        boolean enabledStoredProcedureHasNoSchemaAllowlist =
                sp != null && sp.isEnabled() && EmptyValues.isEmpty(sp.getAllowedSchemas());
        if (enabledStoredProcedureHasNoSchemaAllowlist) {
            violations.add("batch.worker.executors.stored-proc.enabled=true 但 allowedSchemas 为空"
                    + " — prod profile 必须配 batch.worker.executors.stored-proc.allowed-schemas"
                    + " 限定可调用的 schema(默认空=允许全部,prod 风险过大)");
        }
        if (sp != null && sp.isEnabled()) {
            if (sp.getAllowedDataSourceBeans() == null) {
                violations.add("batch.worker.executors.stored-proc.allowed-data-source-beans must not be null");
            }
            addBusinessDataSourceViolations(
                    violations,
                    "stored-proc",
                    sp.getDataSourceBeanName(),
                    sp.getAllowedDataSourceBeans(),
                    platformBeans);
        }
    }

    private void auditHttpExecutor(List<String> violations) {
        HttpExecutorProperties http = httpProps.getIfAvailable();
        boolean httpEnabledWithEmptyUnenforcedAllowlist = http != null
                && http.isEnabled()
                && EmptyValues.isEmpty(http.getAllowedHostPatterns())
                && !http.isEnforceAllowlist();
        if (httpEnabledWithEmptyUnenforcedAllowlist) {
            violations.add("batch.worker.executors.http.enabled=true 但 allowedHostPatterns 为空且"
                    + " enforceAllowlist=false — prod profile 必须二选一:"
                    + "(a) 配 batch.worker.executors.http.allowed-host-patterns 列出可访问的出口域名 glob;"
                    + "(b) 置 batch.worker.executors.http.enforce-allowlist=true 让空白名单语义变成"
                    + " fail-closed 拒绝全部");
        }
    }

    private void auditShellExecutor(List<String> violations) {
        ShellExecutorProperties shell = shellProps.getIfAvailable();
        boolean enabledShellHasNoCommandAllowlist =
                shell != null && shell.isEnabled() && EmptyValues.isEmpty(shell.getCommandWhitelist());
        if (enabledShellHasNoCommandAllowlist) {
            violations.add("batch.worker.executors.shell.enabled=true 但 commandWhitelist 为空"
                    + " — prod profile 必须配 batch.worker.executors.shell.command-whitelist"
                    + " 列出允许执行的程序绝对路径(默认空=允许全部 program,任意 RCE 风险)");
        }
    }

    private void auditSparkSubmitExecutor(List<String> violations) {
        SparkSubmitExecutorProperties spark = sparkProps.getIfAvailable();
        boolean enabledSparkHasNoResourceAllowlist =
                spark != null && spark.isEnabled() && EmptyValues.isEmpty(spark.getAppResourceAllowlist());
        if (enabledSparkHasNoResourceAllowlist) {
            violations.add("batch.worker.executors.spark-submit.enabled=true 但 appResourceAllowlist 为空"
                    + " — prod profile 必须配 batch.worker.executors.spark-submit.app-resource-allowlist"
                    + " 列出允许提交的 jar/.py 前缀(默认空=允许提交任意 jar,等同任意代码执行 RCE)");
        }
    }

    /**
     * 解析当前容器中所有指向平台库的 DataSource bean 名称（含静态平台库 bean、Spring 别名及包装平台库实例的 DelegatingDataSource）。
     */
    Set<String> resolvePlatformDataSourceBeans() {
        Set<String> platformBeans = new LinkedHashSet<>(PLATFORM_DATA_SOURCE_BEANS);
        if (beanFactory == null) {
            return platformBeans;
        }
        Set<DataSource> platformTargets = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String platformBean : PLATFORM_DATA_SOURCE_BEANS) {
            platformBeans.addAll(Arrays.asList(beanFactory.getAliases(platformBean)));
            collectPlatformTargets(platformBean, platformTargets);
        }
        if (EmptyValues.isEmpty(platformTargets)) {
            return platformBeans;
        }
        for (String candidateName : beanFactory.getBeanNamesForType(DataSource.class, false, false)) {
            if (!beanFactory.containsSingleton(candidateName)) {
                continue;
            }
            Object candidateBean = beanFactory.getSingleton(candidateName);
            if (candidateBean instanceof DataSource candidateDataSource
                    && pointsToAnyTarget(candidateDataSource, platformTargets)) {
                platformBeans.add(candidateName);
                platformBeans.addAll(Arrays.asList(beanFactory.getAliases(candidateName)));
            }
        }
        return platformBeans;
    }

    private void collectPlatformTargets(String beanName, Set<DataSource> platformTargets) {
        if (!beanFactory.containsSingleton(beanName)) {
            return;
        }
        Object rawBean = beanFactory.getSingleton(beanName);
        if (!(rawBean instanceof DataSource dataSource)) {
            return;
        }
        DataSource current = dataSource;
        while (current != null && platformTargets.add(current)) {
            if (current instanceof DelegatingDataSource delegating) {
                current = delegating.getTargetDataSource();
            } else {
                current = null;
            }
        }
    }

    private static boolean pointsToAnyTarget(DataSource candidate, Set<DataSource> platformTargets) {
        Set<DataSource> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        DataSource current = candidate;
        while (current != null && visited.add(current)) {
            if (platformTargets.contains(current)) {
                return true;
            }
            if (current instanceof DelegatingDataSource delegating) {
                current = delegating.getTargetDataSource();
            } else {
                current = null;
            }
        }
        return false;
    }

    /**
     * SQL/存储过程任务只能连业务库：未配置默认 bean 时任务会回落到 Atomic 进程的平台库，用 Worker 账号读写平台表，
     * 绕过 Orchestrator 的状态所有权；把平台库 bean（含底层池、别名及代理包装）列为默认或白名单同理。
     */
    private static void addBusinessDataSourceViolations(
            List<String> violations,
            String executor,
            String defaultBean,
            Set<String> allowedBeans,
            Set<String> platformBeans) {
        String prefix = "batch.worker.executors." + executor;
        if (EmptyValues.isBlank(defaultBean)) {
            violations.add(prefix + ".enabled=true 但未配置 " + prefix + ".data-source-bean-name"
                    + " — 任务不带 dataSourceBean 时会回落到平台库,必须显式指定业务库 DataSource bean");
        }
        Set<String> matchedPlatformBeans = new LinkedHashSet<>();
        if (EmptyValues.isNotBlank(defaultBean)) {
            String trimmedDefault = defaultBean.trim();
            if (platformBeans.contains(trimmedDefault)) {
                matchedPlatformBeans.add(trimmedDefault);
            }
        }
        if (allowedBeans != null) {
            for (String allowed : allowedBeans) {
                if (EmptyValues.isNotBlank(allowed)) {
                    String trimmedAllowed = allowed.trim();
                    if (platformBeans.contains(trimmedAllowed)) {
                        matchedPlatformBeans.add(trimmedAllowed);
                    }
                }
            }
        }
        if (EmptyValues.isNotEmpty(matchedPlatformBeans)) {
            violations.add(prefix + " 的 data-source-bean-name / allowed-data-source-beans 含平台库 bean "
                    + matchedPlatformBeans + " — 原子任务只能连业务库,不能使用平台库连接");
        }
    }
}
