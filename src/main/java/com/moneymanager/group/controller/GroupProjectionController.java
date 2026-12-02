package com.moneymanager.group.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionAck;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionPage;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionPreview;
import com.moneymanager.group.dto.GroupProjectionDtos.DraftProjectionPreview;
import com.moneymanager.group.service.GroupExpenseService;
import com.moneymanager.group.service.GroupProjectionService;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
@RequestMapping("/api/v1/users/me/group-projections")
public class GroupProjectionController {
    private final GroupProjectionService projections;
    private final GroupExpenseService expenses;
    private final ObjectReader exactReader;

    public GroupProjectionController(GroupProjectionService projections, GroupExpenseService expenses, ObjectMapper mapper) {
        this.projections = projections;
        this.expenses = expenses;
        this.exactReader = mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @PostMapping("/draft-expenses/{groupId}/preview")
    public ApiResponse<DraftProjectionPreview> previewDraftExpense(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestBody(required = false) String body) {
        return ApiResponse.success(expenses.previewPersonal(userId, groupId, json(body)));
    }

    @GetMapping
    public ApiResponse<ProjectionPage> list(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Long groupId, @RequestParam(required = false) String state,
            @RequestParam(required = false, defaultValue = "0") int page,
            @RequestParam(required = false, defaultValue = "20") int size,
            @RequestParam(required = false, defaultValue = "false") boolean includeSourceLabels) {
        return ApiResponse.success(projections.list(userId, groupId, state, page, size, includeSourceLabels));
    }

    @GetMapping("/settlements/{receiptId}/source")
    public ApiResponse<com.moneymanager.group.dto.GroupProjectionDtos.SettlementSource> settlementSource(
            @AuthenticationPrincipal Long userId, @PathVariable Long receiptId) {
        return ApiResponse.success(projections.settlementSource(userId, receiptId));
    }

    @GetMapping("/expenses/{expenseId}")
    public ApiResponse<com.moneymanager.group.dto.GroupProjectionDtos.ProjectionItem> expenseItem(
            @AuthenticationPrincipal Long userId, @PathVariable Long expenseId) {
        return ApiResponse.success(projections.expenseItem(userId, expenseId));
    }

    @PostMapping("/expenses/{expenseId}/preview")
    public ApiResponse<ProjectionPreview> previewExpense(@AuthenticationPrincipal Long userId,
            @PathVariable Long expenseId, @RequestBody(required = false) String body) {
        return ApiResponse.success(projections.previewExpense(userId, expenseId, json(body)));
    }

    @PostMapping(value = "/expenses/{expenseId}/accept", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> acceptExpense(@AuthenticationPrincipal Long userId, @PathVariable Long expenseId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return stored(projections.acceptExpense(userId, expenseId, key, json(body)));
    }

    @PostMapping("/settlements/{receiptId}/preview")
    public ApiResponse<ProjectionPreview> previewSettlement(@AuthenticationPrincipal Long userId,
            @PathVariable Long receiptId, @RequestBody(required = false) String body) {
        return ApiResponse.success(projections.previewSettlement(userId, receiptId, json(body)));
    }

    @PostMapping(value = "/settlements/{receiptId}/accept", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> acceptSettlement(@AuthenticationPrincipal Long userId, @PathVariable Long receiptId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return stored(projections.acceptSettlement(userId, receiptId, key, json(body)));
    }

    @PostMapping("/settlement-compensations/{compensationId}/preview")
    public ApiResponse<ProjectionPreview> previewCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long compensationId, @RequestBody(required = false) String body) {
        return ApiResponse.success(projections.previewCompensation(userId, compensationId, json(body)));
    }

    @PostMapping(value = "/settlement-compensations/{compensationId}/accept", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> acceptCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long compensationId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return stored(projections.acceptCompensation(userId, compensationId, key, json(body)));
    }

    private ResponseEntity<String> stored(com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse value) {
        return ResponseEntity.status(value.status()).contentType(MediaType.APPLICATION_JSON).body(value.body());
    }

    private JsonNode json(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            return exactReader.readValue(body);
        } catch (JacksonException malformed) {
            throw new com.moneymanager.common.exception.ApiException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    com.moneymanager.common.exception.ErrorCode.BAD_REQUEST, "Invalid request");
        }
    }
}
