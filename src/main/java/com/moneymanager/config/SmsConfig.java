package com.moneymanager.config;

import com.moneymanager.auth.service.SmsService;
import com.moneymanager.auth.service.SmsDeliveryException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import tools.jackson.databind.ObjectMapper;

@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "app.otp.enabled", havingValue = "true")
@Configuration
public class SmsConfig {
    @Bean
    public SmsService smsService(@Value("${app.sms.provider:http}") String provider,
                                 @Value("${app.sms.endpoint:}") String endpoint,
                                 @Value("${app.sms.api-key:}") String apiKey,
                                 Environment environment, ObjectMapper mapper) {
        if ("noop".equals(provider)) {
            if (Arrays.stream(environment.getActiveProfiles()).noneMatch(profile -> profile.equals("dev") || profile.equals("test"))) {
                throw new IllegalStateException("No-op SMS is allowed only with the dev or test profile");
            }
            return (mobile, otp) -> {};
        }
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        if ("textbelt".equals(provider)) {
            if (apiKey.isBlank() || apiKey.endsWith("_test")) {
                throw new IllegalStateException("Configure an SMS_API_KEY for Textbelt delivery");
            }
            return textbelt(client, mapper, apiKey);
        }
        if (!"http".equals(provider) || apiKey.isBlank() || endpoint.isBlank()) {
            throw new IllegalStateException("Configure an SMS HTTP endpoint and API key");
        }
        URI uri = URI.create(endpoint);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalStateException("SMS endpoint must be an HTTPS URL");
        }
        return (mobile, otp) -> {
            try {
                String body = mapper.writeValueAsString(Map.of("mobileNumber", mobile, "message", "Your verification code is " + otp));
                HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status < 200 || status >= 300) {
                    throw new SmsDeliveryException();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SmsDeliveryException();
            } catch (java.io.IOException exception) {
                throw new SmsDeliveryException();
            }
        };
    }

    static SmsService textbelt(HttpClient client, ObjectMapper mapper, String apiKey) {
        return (mobile, otp) -> {
            try {
                String body = mapper.writeValueAsString(Map.of("phone", mobile, "key", apiKey,
                        "message", "Your Money Manager verification code is " + otp));
                HttpRequest request = HttpRequest.newBuilder(URI.create("https://textbelt.com/text"))
                        .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() / 100 != 2 || !mapper.getNodeFactory().booleanNode(true)
                    .equals(mapper.readTree(response.body()).path("success"))) {
                    throw new SmsDeliveryException();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SmsDeliveryException();
            } catch (java.io.IOException | tools.jackson.core.JacksonException exception) {
                throw new SmsDeliveryException();
            }
        };
    }
}