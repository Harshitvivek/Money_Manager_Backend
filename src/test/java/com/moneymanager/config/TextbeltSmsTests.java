package com.moneymanager.config;

import com.moneymanager.auth.service.SmsDeliveryException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TextbeltSmsTests {
    private final HttpClient client = mock(HttpClient.class);
    private final ObjectMapper mapper = spy(new ObjectMapper());

    @SuppressWarnings("unchecked")
    private void respond(int status, String body) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        doReturn(response).when(client).send(any(), any());
    }

    private void send() {
        SmsConfig.textbelt(client, mapper, "textbelt").sendOtp("+12025550123", "012345");
    }

    @Test
    void submitsApplicationCodeToTextbelt() throws Exception {
        respond(200, "{\"success\":true,\"textId\":123}");
        send();
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).send(request.capture(), any());
        assertEquals("https://textbelt.com/text", request.getValue().uri().toString());
        assertEquals("POST", request.getValue().method());
        assertEquals("application/json", request.getValue().headers().firstValue("Content-Type").orElseThrow());
        verify(mapper).writeValueAsString(Map.of("phone", "+12025550123", "key", "textbelt",
                "message", "Your Money Manager verification code is 012345"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"success\":false,\"quotaRemaining\":0}", "{}", "{\"success\":\"true\"}", "invalid", ""})
    void requiresExplicitAcceptance(String body) throws Exception {
        respond(200, body);
        assertThrows(SmsDeliveryException.class, this::send);
    }

    @Test
    void rejectsHttpFailure() throws Exception {
        respond(503, "{\"success\":true}");
        assertThrows(SmsDeliveryException.class, this::send);
    }
}