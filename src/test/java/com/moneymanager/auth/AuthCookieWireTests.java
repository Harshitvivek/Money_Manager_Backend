package com.moneymanager.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthCookieWireTests {
    @LocalServerPort
    private int port;

    @Test
    void csrfCookieKeepsItsSecurityAttributesOnTheServletWire() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/csrf"))
                .GET().build();
        HttpResponse<Void> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
        assertThat(response.statusCode()).isEqualTo(200);
        String header = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith("__Host-XSRF-TOKEN="))
                .findFirst().orElseThrow(() -> new AssertionError("Missing CSRF cookie"));
        assertThat(Arrays.stream(header.split(";")).skip(1).map(String::trim).toList())
                .contains("Secure", "HttpOnly", "SameSite=None", "Path=/");
    }
}
