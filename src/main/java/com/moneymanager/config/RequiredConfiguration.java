package com.moneymanager.config;

import com.moneymanager.security.JwtService;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class RequiredConfiguration {
    @Bean
    static BeanFactoryPostProcessor requiredConfigurationValidator(Environment environment) {
        return beanFactory -> {
            JwtService.validateSigningSecret(property(environment, "app.jwt.secret", "JWT_SECRET"));
            String url = requiredProperty(environment, "spring.datasource.url", "DB_URL");
            requiredProperty(environment, "spring.datasource.username", "DB_USERNAME");
            if (!(environment.matchesProfiles("test") && url.startsWith("jdbc:h2:mem:"))) {
                requiredProperty(environment, "spring.datasource.password", "DB_PASSWORD");
            }
        };
    }

    private static String requiredProperty(Environment environment, String name, String variable) {
        String value = property(environment, name, variable);
        if (value.isBlank()) {
            throw new IllegalStateException(variable + " must be set in the deployment configuration");
        }
        return value;
    }

    private static String property(Environment environment, String name, String variable) {
        try {
            return environment.getProperty(name, "");
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(variable + " could not be resolved; check the deployment configuration");
        }
    }
}
