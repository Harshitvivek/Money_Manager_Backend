package com.moneymanager.common.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/health")
public class HealthController {
    @GetMapping
    public HealthStatus health() {
        return new HealthStatus(true);
    }

    public record HealthStatus(boolean success) {
    }
}