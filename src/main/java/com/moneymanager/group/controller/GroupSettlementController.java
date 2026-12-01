package com.moneymanager.group.controller;

import static com.moneymanager.group.controller.GroupRequests.page;
import static com.moneymanager.group.controller.GroupRequests.user;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupSettlementDtos.Compensation;
import com.moneymanager.group.dto.GroupSettlementDtos.Settlement;
import com.moneymanager.group.dto.GroupSettlementDtos.SettlementSummary;
import com.moneymanager.group.service.GroupSettlementService;
import org.springframework.http.HttpStatus;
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

/**
 * Counterpart-confirmed settlements. Every write requires {@code Idempotency-Key}; a same-key retry replays the
 * stored acknowledgment and a same-key different payload is rejected.
 */
@RestController
@RequestMapping("/api/v1/groups/{groupId}")
public class GroupSettlementController {
    private final GroupSettlementService settlements;
    /** Money is read losslessly: JSON fractions become BigDecimal, never binary floating point. */
    private final ObjectReader exactReader;

    public GroupSettlementController(GroupSettlementService settlements, ObjectMapper mapper) {
        this.settlements = settlements;
        this.exactReader = mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @PostMapping(path = "/settlements", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> propose(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.propose(user(userId), groupId, key, json(body)));
    }

    @GetMapping("/settlements")
    public ApiResponse<PageResponse<SettlementSummary>> list(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) String state,
            @RequestParam(required = false) Long positionId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(settlements.list(user(userId), groupId, state, positionId, page(page, size)));
    }

    @GetMapping("/settlements/{settlementId}")
    public ApiResponse<Settlement> get(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long settlementId) {
        return ApiResponse.success(settlements.get(user(userId), groupId, settlementId));
    }

    @PostMapping(path = "/settlements/{settlementId}/confirm", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> confirm(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long settlementId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.confirm(user(userId), groupId, settlementId, key, json(body)));
    }

    @PostMapping(path = "/settlements/{settlementId}/reject", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> reject(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long settlementId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.reject(user(userId), groupId, settlementId, key, json(body)));
    }

    @PostMapping(path = "/settlements/{settlementId}/cancel", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> cancel(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long settlementId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.cancel(user(userId), groupId, settlementId, key, json(body)));
    }

    @PostMapping(path = "/settlements/{settlementId}/compensations", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> proposeCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long settlementId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.proposeCompensation(user(userId), groupId, settlementId, key,
                json(body)));
    }

    @GetMapping("/settlement-compensations/{compensationId}")
    public ApiResponse<Compensation> getCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long compensationId) {
        return ApiResponse.success(settlements.getCompensation(user(userId), groupId, compensationId));
    }

    @PostMapping(path = "/settlement-compensations/{compensationId}/confirm",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> confirmCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long compensationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.confirmCompensation(user(userId), groupId, compensationId, key,
                json(body)));
    }

    @PostMapping(path = "/settlement-compensations/{compensationId}/reject",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> rejectCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long compensationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.rejectCompensation(user(userId), groupId, compensationId, key,
                json(body)));
    }

    @PostMapping(path = "/settlement-compensations/{compensationId}/cancel",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> cancelCompensation(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long compensationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(settlements.cancelCompensation(user(userId), groupId, compensationId, key,
                json(body)));
    }

    private JsonNode json(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            return exactReader.readValue(body);
        } catch (JacksonException malformed) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid request");
        }
    }
}
