package com.moneymanager.category.controller;

import com.moneymanager.category.dto.CategoryRequest;
import com.moneymanager.category.dto.CategoryResponses.CategoryPage;
import com.moneymanager.category.dto.CategoryResponses.CategoryResponse;
import com.moneymanager.category.entity.CategoryStatus;
import com.moneymanager.category.service.CategoryService;
import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/categories")
public class CategoryController {
    private static final Set<String> SORT_FIELDS = Set.of("id", "name", "type", "status", "createdAt", "updatedAt");
    private final CategoryService categories;

    public CategoryController(CategoryService categories) {
        this.categories = categories;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<CategoryResponse>> create(@AuthenticationPrincipal Long userId,
                                                                  @Valid @RequestBody CategoryRequest request,
                                                                  BindingResult result) {
        validate(request, result);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(categories.create(requireUserId(userId), request)));
    }

    @GetMapping
    public ApiResponse<CategoryPage> list(@AuthenticationPrincipal Long userId,
                                          @RequestParam(required = false) String type,
                                          @RequestParam(required = false) String status,
                                          @RequestParam(required = false) String search,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "20") int size,
                                          @RequestParam(defaultValue = "createdAt") String sortBy,
                                          @RequestParam(defaultValue = "desc") String sortDirection) {
        if (page < 0 || size < 1 || size > 100 || !SORT_FIELDS.contains(sortBy)
                || !("asc".equalsIgnoreCase(sortDirection) || "desc".equalsIgnoreCase(sortDirection))
                || (search != null && search.length() > 100)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid category filters or pagination");
        }
        Sort.Direction direction = Sort.Direction.valueOf(sortDirection.toUpperCase(Locale.ROOT));
        Sort sort = Sort.by(direction, sortBy);
        if (!"id".equals(sortBy)) {
            sort = sort.and(Sort.by(direction, "id"));
        }
        Pageable pageable = PageRequest.of(page, size, sort);
        return ApiResponse.success(categories.list(requireUserId(userId), type, status, search, pageable));
    }

    @GetMapping("/{id}")
    public ApiResponse<CategoryResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(categories.get(requireUserId(userId), id));
    }

    @PutMapping("/{id}")
    public ApiResponse<CategoryResponse> update(@AuthenticationPrincipal Long userId, @PathVariable Long id,
                                                 @Valid @RequestBody CategoryRequest request, BindingResult result) {
        validate(request, result);
        return ApiResponse.success(categories.update(requireUserId(userId), id, request));
    }

    @PatchMapping("/{id}/deactivate")
    public ApiResponse<CategoryResponse> deactivate(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(categories.changeStatus(requireUserId(userId), id, CategoryStatus.INACTIVE));
    }

    @PatchMapping("/{id}/activate")
    public ApiResponse<CategoryResponse> activate(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(categories.changeStatus(requireUserId(userId), id, CategoryStatus.ACTIVE));
    }

    private void validate(CategoryRequest request, BindingResult result) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        result.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        if (!errors.isEmpty()) {
            ErrorCode code = errors.containsKey("type") ? ErrorCode.INVALID_CATEGORY_TYPE : ErrorCode.VALIDATION_ERROR;
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "Request validation failed", errors);
        }
    }

    private Long requireUserId(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.CATEGORY_ACCESS_DENIED, "Access denied");
        }
        return userId;
    }
}