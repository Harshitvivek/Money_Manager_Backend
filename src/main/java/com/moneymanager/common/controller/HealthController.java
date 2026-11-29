package com.moneymanager.common.controller;

import com.moneymanager.common.dto.ApiResponse;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/health")
public class HealthController {
    @GetMapping
    public ApiResponse<HealthStatus> health() {
        return ApiResponse.success(new HealthStatus("UP", Instant.now()));
    }

    public record HealthStatus(String status, Instant timestamp) {
    }
}