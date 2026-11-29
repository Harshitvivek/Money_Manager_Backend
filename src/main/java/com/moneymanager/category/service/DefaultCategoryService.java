package com.moneymanager.category.service;

import com.moneymanager.category.entity.Category;
import com.moneymanager.category.entity.CategoryStatus;
import com.moneymanager.category.entity.CategoryType;
import com.moneymanager.category.repository.CategoryRepository;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultCategoryService {
    private static final List<String> EXPENSES = List.of("Food", "Grocery", "Transportation", "Shopping", "Rent",
            "Medical", "Education", "Bills", "Entertainment", "Other");
    private static final List<String> INCOME = List.of("Salary", "Business", "Interest", "Other");
    private final CategoryRepository categories;
    private final UserRepository users;

    public DefaultCategoryService(CategoryRepository categories, UserRepository users) {
        this.categories = categories;
        this.users = users;
    }

    @Transactional
    public void initializeDefaults(Long userId) {
        User user = users.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException("User not found"));
        Instant now = Instant.now();
        createMissing(user, CategoryType.EXPENSE, EXPENSES, now);
        createMissing(user, CategoryType.INCOME, INCOME, now);
    }

    private void createMissing(User user, CategoryType type, List<String> names, Instant now) {
        for (String name : names) {
            if (!categories.existsByUserIdAndTypeAndNameIgnoreCase(user.getId(), type, name)) {
                Category category = new Category();
                category.setUser(user);
                category.setName(name);
                category.setType(type);
                category.setStatus(CategoryStatus.ACTIVE);
                category.setCreatedAt(now);
                category.setUpdatedAt(now);
                categories.save(category);
            }
        }
    }
}