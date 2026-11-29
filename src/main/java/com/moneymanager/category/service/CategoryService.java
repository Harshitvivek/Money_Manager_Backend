package com.moneymanager.category.service;

import com.moneymanager.category.dto.CategoryRequest;
import com.moneymanager.category.dto.CategoryResponses.CategoryPage;
import com.moneymanager.category.dto.CategoryResponses.CategoryResponse;
import com.moneymanager.category.entity.Category;
import com.moneymanager.category.entity.CategoryStatus;
import com.moneymanager.category.entity.CategoryType;
import com.moneymanager.category.repository.CategoryRepository;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.entity.User;
import com.moneymanager.transaction.repository.TransactionCategoryHistoryRepository;
import com.moneymanager.user.repository.UserRepository;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CategoryService {
    private final CategoryRepository categories;
    private final UserRepository users;
    private final TransactionCategoryHistoryRepository categoryHistory;

    public CategoryService(CategoryRepository categories, UserRepository users, TransactionCategoryHistoryRepository categoryHistory) {
        this.categories = categories;
        this.users = users;
        this.categoryHistory = categoryHistory;
    }

    @Transactional
    public CategoryResponse create(Long userId, CategoryRequest request) {
        CategoryType type = parseType(request.getType(), true);
        User user = lockUser(userId);
        String name = request.getName().strip();
        if (categories.existsByUserIdAndTypeAndNameIgnoreCase(userId, type, name)) {
            throw duplicateName();
        }
        Instant now = Instant.now();
        Category category = new Category();
        category.setUser(user);
        category.setName(name);
        category.setType(type);
        category.setStatus(CategoryStatus.ACTIVE);
        category.setCreatedAt(now);
        category.setUpdatedAt(now);
        return response(categories.saveAndFlush(category));
    }

    @Transactional(readOnly = true)
    public CategoryPage list(Long userId, String typeValue, String statusValue, String search, Pageable pageable) {
        CategoryType type = parseType(typeValue, false);
        CategoryStatus status = parseStatus(statusValue);
        Specification<Category> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(builder.equal(root.get("user").get("id"), userId));
            if (type != null) {
                predicates.add(builder.equal(root.get("type"), type));
            }
            if (status != null) {
                predicates.add(builder.equal(root.get("status"), status));
            }
            if (search != null && !search.isBlank()) {
                String escaped = search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\")
                        .replace("%", "\\%").replace("_", "\\_");
                predicates.add(builder.like(builder.lower(root.get("name")), "%" + escaped + "%", '\\'));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<Category> page = categories.findAll(specification, pageable);
        return new CategoryPage(page.getContent().stream().map(this::response).toList(), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    @Transactional(readOnly = true)
    public CategoryResponse get(Long userId, Long categoryId) {
        return response(find(userId, categoryId));
    }

    @Transactional
    public CategoryResponse update(Long userId, Long categoryId, CategoryRequest request) {
        CategoryType type = parseType(request.getType(), true);
        lockUser(userId);
        Category category = findForUpdate(userId, categoryId);
        if (category.getType() != type && categoryHistory.existsForCategory(userId, categoryId)) {
            throw error(HttpStatus.CONFLICT, ErrorCode.CATEGORY_IN_USE, "Category type cannot be changed after use");
        }
        String name = request.getName().strip();
        if (categories.existsByUserIdAndTypeAndNameIgnoreCaseAndIdNot(userId, type, name, categoryId)) {
            throw duplicateName();
        }
        category.setName(name);
        category.setType(type);
        category.setUpdatedAt(Instant.now());
        return response(category);
    }

    @Transactional
    public CategoryResponse changeStatus(Long userId, Long categoryId, CategoryStatus target) {
        Category category = findForUpdate(userId, categoryId);
        if (category.getStatus() == target) {
            if (target == CategoryStatus.INACTIVE) {
                throw error(HttpStatus.CONFLICT, ErrorCode.CATEGORY_ALREADY_INACTIVE, "Category is already inactive");
            }
            throw error(HttpStatus.CONFLICT, ErrorCode.CATEGORY_ALREADY_ACTIVE, "Category is already active");
        }
        category.setStatus(target);
        category.setUpdatedAt(Instant.now());
        return response(category);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Category lockActiveCategory(Long userId, Long categoryId, CategoryType expectedType) {
        Category category = findForUpdate(userId, categoryId);
        if (category.getStatus() != CategoryStatus.ACTIVE) {
            throw error(HttpStatus.CONFLICT, ErrorCode.CATEGORY_INACTIVE, "Category is inactive");
        }
        if (category.getType() != expectedType) {
            throw invalidType();
        }
        return category;
    }

    private User lockUser(Long userId) {
        return users.findByIdForUpdate(userId).orElseThrow(() ->
                error(HttpStatus.FORBIDDEN, ErrorCode.CATEGORY_ACCESS_DENIED, "Access denied"));
    }

    private Category find(Long userId, Long categoryId) {
        return categories.findByIdAndUserId(categoryId, userId).orElseThrow(this::notFound);
    }

    private Category findForUpdate(Long userId, Long categoryId) {
        return categories.findLockedByIdAndUserId(categoryId, userId).orElseThrow(this::notFound);
    }

    private CategoryType parseType(String value, boolean required) {
        if (value == null && !required) {
            return null;
        }
        try {
            return CategoryType.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalidType();
        }
    }

    private CategoryStatus parseStatus(String value) {
        if (value == null) {
            return null;
        }
        try {
            return CategoryStatus.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid category status");
        }
    }

    private CategoryResponse response(Category category) {
        return new CategoryResponse(category.getId(), category.getName(), category.getType(), category.getStatus(),
                category.getCreatedAt(), category.getUpdatedAt());
    }

    private ApiException invalidType() {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY_TYPE, "Invalid category type",
                Map.of("type", "Invalid category type"));
    }

    private ApiException notFound() {
        return error(HttpStatus.NOT_FOUND, ErrorCode.CATEGORY_NOT_FOUND, "Category not found");
    }

    private ApiException duplicateName() {
        return error(HttpStatus.CONFLICT, ErrorCode.CATEGORY_NAME_ALREADY_EXISTS, "Category name already exists for this type");
    }

    private ApiException error(HttpStatus status, ErrorCode code, String message) {
        return new ApiException(status, code, message);
    }
}