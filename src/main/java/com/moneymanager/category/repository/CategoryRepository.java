package com.moneymanager.category.repository;

import com.moneymanager.category.entity.Category;
import com.moneymanager.category.entity.CategoryType;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;

public interface CategoryRepository extends JpaRepository<Category, Long>, JpaSpecificationExecutor<Category> {
	Optional<Category> findByIdAndUserId(Long id, Long userId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	Optional<Category> findLockedByIdAndUserId(Long id, Long userId);

	boolean existsByUserIdAndTypeAndNameIgnoreCase(Long userId, CategoryType type, String name);

	boolean existsByUserIdAndTypeAndNameIgnoreCaseAndIdNot(Long userId, CategoryType type, String name, Long id);
}