package com.moneymanager.group.controller;

import static com.moneymanager.group.controller.GroupRequests.page;
import static com.moneymanager.group.controller.GroupRequests.user;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.BalancesResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpenseChangePreview;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpensePreview;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpenseRevisionResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupExpenseResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupExpenseSummary;
import com.moneymanager.group.dto.GroupExpenseDtos.PositionResponse;
import com.moneymanager.group.service.GroupExpenseService;
import com.moneymanager.group.service.GroupExpenseService.ExpenseFilter;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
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

@RestController
@RequestMapping("/api/v1/groups/{groupId}")
public class GroupExpenseController {
    private final GroupExpenseService expenses;
    /** Money is read losslessly: JSON fractions become BigDecimal, never binary floating point. */
    private final ObjectReader exactReader;

    public GroupExpenseController(GroupExpenseService expenses, ObjectMapper mapper) {
        this.expenses = expenses;
        this.exactReader = mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    /** {@code Idempotency-Key} is required; a same-key retry replays the stored {@code 201} acknowledgment. */
    @PostMapping(path = "/expenses", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> create(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(expenses.create(user(userId), groupId, key, json(body)));
    }

    @PostMapping("/expenses/preview")
    public ApiResponse<ExpensePreview> preview(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestBody(required = false) String body) {
        return ApiResponse.success(expenses.preview(user(userId), groupId, json(body)));
    }

    @GetMapping("/expenses")
    public ApiResponse<PageResponse<GroupExpenseSummary>> list(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) Long groupCategoryId,
            @RequestParam(required = false) Long authorMembershipId,
            @RequestParam(required = false) Long participantMembershipId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String searchTerm,
            @RequestParam(required = false) Long memberMembershipId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        ExpenseFilter filter = new ExpenseFilter(fromDate, toDate, groupCategoryId, authorMembershipId,
                participantMembershipId, status, searchTerm, memberMembershipId);
        return ApiResponse.success(expenses.list(user(userId), groupId, filter, page(page, size)));
    }

    @GetMapping("/expenses/{expenseId}")
    public ApiResponse<GroupExpenseResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long expenseId) {
        return ApiResponse.success(expenses.get(user(userId), groupId, expenseId));
    }

    /** Author-only correction. {@code Idempotency-Key} is required; a same-key retry replays the stored {@code 200}. */
    @PostMapping(path = "/expenses/{expenseId}/corrections", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> correct(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long expenseId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(expenses.correct(user(userId), groupId, expenseId, key, json(body)));
    }

    @PostMapping("/expenses/{expenseId}/corrections/preview")
    public ApiResponse<ExpenseChangePreview> previewCorrection(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long expenseId, @RequestBody(required = false) String body) {
        return ApiResponse.success(expenses.previewCorrection(user(userId), groupId, expenseId, json(body)));
    }

    /** Author-only reversal. {@code Idempotency-Key} is required; a same-key retry replays the stored {@code 200}. */
    @PostMapping(path = "/expenses/{expenseId}/reverse", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> reverse(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long expenseId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        return GroupRequests.stored(expenses.reverse(user(userId), groupId, expenseId, key, json(body)));
    }

    @PostMapping("/expenses/{expenseId}/reverse/preview")
    public ApiResponse<ExpenseChangePreview> previewReversal(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long expenseId, @RequestBody(required = false) String body) {
        return ApiResponse.success(expenses.previewReversal(user(userId), groupId, expenseId, json(body)));
    }

    @GetMapping("/expenses/{expenseId}/revisions")
    public ApiResponse<PageResponse<ExpenseRevisionResponse>> revisions(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long expenseId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(expenses.revisions(user(userId), groupId, expenseId, page(page, size)));
    }

    @GetMapping("/positions")
    public ApiResponse<PageResponse<PositionResponse>> positions(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) Long membershipId,
            @RequestParam(required = false, defaultValue = "false") boolean outstandingOnly,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(expenses.positions(user(userId), groupId, membershipId, outstandingOnly,
                page(page, size)));
    }

    @GetMapping("/positions/{positionId}")
    public ApiResponse<PositionResponse> position(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long positionId) {
        return ApiResponse.success(expenses.position(user(userId), groupId, positionId));
    }

    @GetMapping("/balances")
    public ApiResponse<BalancesResponse> balances(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(expenses.balances(user(userId), groupId, page(page, size)));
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
