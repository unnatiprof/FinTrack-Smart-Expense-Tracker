
package com.unnati.fintrack.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.unnati.fintrack.entity.Category;
import com.unnati.fintrack.enums.CategoryStatus;
import com.unnati.fintrack.enums.CategoryType;

public interface CategoryRepository extends JpaRepository<Category, Long> {

    List<Category> findByCategory(CategoryType category);

    List<Category> findByStatus(CategoryStatus status);

    Optional<Category> findByNameIgnoreCase(String name);

    List<Category> findByNameContainingIgnoreCase(String keyword);

    List<Category> findByUser_Email(String email);

    Optional<Category> findByIdAndUser_Email(Long id, String email);

    List<Category> findByUserIsNull();

    Optional<Category> findByIdAndUserIsNull(Long id);

    List<Category> findByUser_EmailOrUserIsNull(String email);

    List<Category> findByUser_EmailAndSourceCategoryId(
            String email,
            Long sourceCategoryId
    );

    // Check duplicates only among ACTIVE categories.
    boolean existsByNameIgnoreCaseAndUser_EmailAndStatus(
            String name,
            String email,
            CategoryStatus status
    );

    // Exclude the category being edited.
    boolean existsByNameIgnoreCaseAndUser_EmailAndIdNotAndStatus(
            String name,
            String email,
            Long id,
            CategoryStatus status
    );

    boolean existsByNameIgnoreCaseAndUser_Email(
            String name,
            String email
    );

    boolean existsByNameIgnoreCase(String name);

    boolean existsByNameIgnoreCaseAndUser_EmailAndIdNot(
            String name,
            String email,
            Long id
    );
}//#
