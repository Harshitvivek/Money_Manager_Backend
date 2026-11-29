package com.moneymanager.category.dto;

import com.moneymanager.category.entity.CategoryStatus;
import com.moneymanager.category.entity.CategoryType;
import java.time.Instant;
import java.util.List;

public final class CategoryResponses {
    private CategoryResponses() {
    }

    public record CategoryResponse(Long id, String name, CategoryType type, CategoryStatus status,
                                   Instant createdAt, Instant updatedAt) {}
    public record CategoryPage(List<CategoryResponse> items, int page, int size, long totalElements, int totalPages) {}
}