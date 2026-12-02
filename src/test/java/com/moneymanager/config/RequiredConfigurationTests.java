package com.moneymanager.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.moneymanager.MoneyManagerApplication;
import com.moneymanager.auth.service.TokenService;
import com.moneymanager.security.JwtService;
import java.io.InputStream;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@ExtendWith(OutputCaptureExtension.class)
class RequiredConfigurationTests {
    private final String signingKey = randomSigningKey();
    private final String disposablePassword = UUID.randomUUID().toString();

    @Test
    void missingSigningKeyStopsTheApplicationBeforeDatasourceInitialization() {
        AtomicBoolean datasourceCreated = new AtomicBoolean();
        new ApplicationContextRunner()
                .withUserConfiguration(MoneyManagerApplication.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("production"))
                .withPropertyValues("app.jwt.secret=",
                        "spring.datasource.url=jdbc:h2:mem:configuration_test",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=" + disposablePassword)
                .withBean(DataSource.class, () -> datasource(datasourceCreated))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasMessageContaining("JWT_SECRET");
                    assertThat(datasourceCreated).isFalse();
                });
    }

    @Test
    void weakSigningKeysFailWithoutLoggingTheirValues(CapturedOutput output) {
        for (String weakKey : new String[] {"tiny!", "x".repeat(32), "0123456789abcdef".repeat(2)}) {
            AtomicBoolean datasourceCreated = new AtomicBoolean();
            productionContext(datasourceCreated).withPropertyValues("app.jwt.secret=" + weakKey)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure()).hasMessageContaining("JWT_SECRET");
                        assertThat(datasourceCreated).isFalse();
                    });
            assertThat(output.getAll().contains(weakKey)).as("Signing key must not appear in logs").isFalse();
        }
    }

    @Test
    void unresolvedSigningKeyIsReportedWithoutItsValue(CapturedOutput output) {
        String unresolvedKey = "${MISSING_" + signingKey + "}";
        AtomicBoolean datasourceCreated = new AtomicBoolean();
        productionContext(datasourceCreated).withPropertyValues("app.jwt.secret=" + unresolvedKey)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasMessageContaining("JWT_SECRET");
                    assertThat(datasourceCreated).isFalse();
                });
        assertThat(output.getAll().contains(signingKey)).as("Signing key must not appear in logs").isFalse();
    }

    @Test
    void datasourceSettingsAreRequiredBeforeDatasourceInitialization() {
        Map<String, String> missing = Map.of(
                "spring.datasource.url=", "DB_URL",
                "spring.datasource.username=", "DB_USERNAME",
                "spring.datasource.password=", "DB_PASSWORD");
        missing.forEach((setting, variable) -> {
            AtomicBoolean datasourceCreated = new AtomicBoolean();
            productionContext(datasourceCreated).withPropertyValues(setting).run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasMessageContaining(variable);
                assertThat(datasourceCreated).isFalse();
            });
        });
    }

    @Test
    void configuredProductionContextStartsAndTestH2MayUseABlankPassword() {
        AtomicBoolean productionDatasource = new AtomicBoolean();
        productionContext(productionDatasource).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(productionDatasource).isTrue();
        });

        AtomicBoolean testDatasource = new AtomicBoolean();
        productionContext(testDatasource)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
                .withPropertyValues("spring.datasource.password=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(testDatasource).isTrue();
                });
    }

    @Test
    void testProfileStillRequiresAPasswordForNonMemoryDatabases() {
        AtomicBoolean datasourceCreated = new AtomicBoolean();
        productionContext(datasourceCreated)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
                .withPropertyValues("spring.datasource.url=jdbc:mysql://127.0.0.1:1/disposable",
                        "spring.datasource.password=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasMessageContaining("DB_PASSWORD");
                    assertThat(datasourceCreated).isFalse();
                });
    }

    @Test
    void environmentVariablesControlCredentialsAndDurations() throws Exception {
        String disposableUrl = "jdbc:h2:mem:property_binding_test";
        Map<String, Object> settings = Map.of(
                "DB_URL", disposableUrl,
                "DB_USERNAME", "sa",
                "DB_PASSWORD", disposablePassword,
                "JWT_SECRET", signingKey);
        PropertySourcesPropertyResolver defaults = applicationProperties(settings);
        assertThat(disposableUrl.equals(defaults.getProperty("spring.datasource.url"))).isTrue();
        assertThat(defaults.getProperty("spring.datasource.username")).isEqualTo("sa");
        assertThat(disposablePassword.equals(defaults.getProperty("spring.datasource.password"))).isTrue();
        assertThat(signingKey.equals(defaults.getProperty("app.jwt.secret"))).isTrue();
        assertThat(defaults.getProperty("app.jwt.access-token-expiry", Duration.class)).isEqualTo(Duration.ofHours(24));
        assertThat(defaults.getProperty("app.jwt.refresh-token-expiry", Duration.class)).isEqualTo(Duration.ofHours(24));

        PropertySourcesPropertyResolver overrides = applicationProperties(Map.of(
                "JWT_ACCESS_TOKEN_EXPIRY", "37m",
                "JWT_REFRESH_TOKEN_EXPIRY", "9d"));
        assertThat(overrides.getProperty("app.jwt.access-token-expiry", Duration.class)).isEqualTo(Duration.ofMinutes(37));
        assertThat(overrides.getProperty("app.jwt.refresh-token-expiry", Duration.class)).isEqualTo(Duration.ofDays(9));
    }

    @Test
    void blankOrNonpositiveDurationsAreRejected() {
        assertThatThrownBy(() -> new JwtService(signingKey, null, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("JWT_ACCESS_TOKEN_EXPIRY");
        assertThatThrownBy(() -> new TokenService(null, null, null, null, Duration.ZERO, false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("JWT_REFRESH_TOKEN_EXPIRY");
    }

    private ApplicationContextRunner productionContext(AtomicBoolean datasourceCreated) {
        return new ApplicationContextRunner()
                .withUserConfiguration(RequiredConfiguration.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("production"))
                .withPropertyValues("app.jwt.secret=" + signingKey,
                        "spring.datasource.url=jdbc:h2:mem:configuration_test",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=" + disposablePassword)
                .withBean(DataSource.class, () -> datasource(datasourceCreated));
    }

    private static DataSource datasource(AtomicBoolean created) {
        created.set(true);
        return new DriverManagerDataSource();
    }

    private static PropertySourcesPropertyResolver applicationProperties(Map<String, Object> variables) throws Exception {
        Properties properties = new Properties();
        try (InputStream input = new ClassPathResource("application.properties").getInputStream()) {
            properties.load(input);
        }
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new MapPropertySource("deployment", variables));
        sources.addLast(new PropertiesPropertySource("application", properties));
        PropertySourcesPropertyResolver resolver = new PropertySourcesPropertyResolver(sources);
        resolver.setConversionService(new ApplicationConversionService());
        return resolver;
    }

    private static String randomSigningKey() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
