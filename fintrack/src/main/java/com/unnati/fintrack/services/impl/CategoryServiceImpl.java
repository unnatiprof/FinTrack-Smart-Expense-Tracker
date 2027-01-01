package com.unnati.fintrack.services.impl;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.unnati.fintrack.entity.Category;
import com.unnati.fintrack.entity.User;
import com.unnati.fintrack.enums.CategoryStatus;
import com.unnati.fintrack.exception.ResourceNotFoundException;
import com.unnati.fintrack.repository.CategoryRepository;
import com.unnati.fintrack.repository.TransactionRepository;
import com.unnati.fintrack.services.CategoryService;
import com.unnati.fintrack.services.UserService;

@Service
@Transactional
public class CategoryServiceImpl implements CategoryService {

    private final CategoryRepository categoryRepository;
    private final UserService userService;
    private final TransactionRepository transactionRepository;

    public CategoryServiceImpl(
            CategoryRepository categoryRepository,
            UserService userService,
            TransactionRepository transactionRepository) {

        this.categoryRepository = categoryRepository;
        this.userService = userService;
        this.transactionRepository = transactionRepository;
    }

    // --------------------------------------------------
    // AUTHENTICATION
    // --------------------------------------------------

    private String getCurrentUserEmail() {

        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null
                || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {

            throw new AccessDeniedException("User not authenticated");
        }

        return authentication.getName();
    }

    private User getCurrentUser(String email) {

        return userService.findByEmail(email)
                .orElseThrow(() ->
                        new ResourceNotFoundException("User not found"));
    }

    // --------------------------------------------------
    // VALIDATION
    // --------------------------------------------------

    private void validateName(String name) {

        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "Category name is required");
        }
    }

    private void validateAllocationAmount(BigDecimal amount) {

        if (amount == null) {
            return;
        }

        if (amount.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException(
                    "Category allocation cannot be negative");
        }
    }

    private boolean isExpenseCategory(Category category) {

        return category.getCategory() != null
                && "EXPENSE".equalsIgnoreCase(
                        category.getCategory().name());
    }

    private BigDecimal getAllocationAmount(Category category) {

        if (category == null || !isExpenseCategory(category)) {
            return BigDecimal.ZERO;
        }

        return category.getAllocationAmount() == null
                ? BigDecimal.ZERO
                : category.getAllocationAmount();
    }

    private void applyAllocationAmount(
            Category target,
            BigDecimal incomingAmount) {

        if (!isExpenseCategory(target)) {
            target.setAllocationAmount(BigDecimal.ZERO);
            return;
        }

        BigDecimal amount = incomingAmount == null
                ? BigDecimal.ZERO
                : incomingAmount;

        validateAllocationAmount(amount);

        target.setAllocationAmount(amount);
    }

    // --------------------------------------------------
    // DUPLICATE VALIDATION
    // --------------------------------------------------

    private void validateActiveDuplicate(
            String name,
            String email,
            Long excludedId) {

        boolean duplicate;

        if (excludedId == null) {

            duplicate = categoryRepository
                    .existsByNameIgnoreCaseAndUser_EmailAndStatus(
                            name.trim(),
                            email,
                            CategoryStatus.ACTIVE);

        } else {

            duplicate = categoryRepository
                    .existsByNameIgnoreCaseAndUser_EmailAndIdNotAndStatus(
                            name.trim(),
                            email,
                            excludedId,
                            CategoryStatus.ACTIVE);
        }

        if (duplicate) {
            throw new IllegalArgumentException(
                    "You already have an active category with this name");
        }
    }

    // --------------------------------------------------
    // GET ALL CATEGORIES
    // --------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<Category> findAll() {

        String email = getCurrentUserEmail();

        List<Category> all =
                categoryRepository.findByUser_EmailOrUserIsNull(email);

        /*
         * Every personal copy, ACTIVE or INACTIVE,
         * hides its corresponding global category.
         */

        Set<Long> copiedSourceIds = all.stream()
                .filter(category -> category.getUser() != null)
                .map(Category::getSourceCategoryId)
                .filter(id -> id != null)
                .collect(Collectors.toSet());

        return all.stream()

                // Only active categories are returned.
                .filter(category ->
                        category.getStatus() == CategoryStatus.ACTIVE)

                // Keep personal categories and global categories
                // that have not been copied by this user.
                .filter(category ->
                        category.getUser() != null
                                || !copiedSourceIds.contains(category.getId()))

                .collect(Collectors.toList());
    }

    // --------------------------------------------------
    // GET CATEGORY BY ID
    // --------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Category findById(Long id) {

        String email = getCurrentUserEmail();

        Category category = categoryRepository
                .findByIdAndUser_Email(id, email)
                .or(() -> categoryRepository.findByIdAndUserIsNull(id))
                .orElseThrow(() ->
                        new ResourceNotFoundException("Category not found"));

        if (category.getStatus() != CategoryStatus.ACTIVE) {
            throw new ResourceNotFoundException("Category not found");
        }

        return category;
    }

    // --------------------------------------------------
    // CREATE CATEGORY
    // --------------------------------------------------

    @Override
    public Category save(Category category) {

        String email = getCurrentUserEmail();

        User user = getCurrentUser(email);

        validateName(category.getName());

        String name = category.getName().trim();

        validateActiveDuplicate(name, email, null);

        validateAllocationAmount(category.getAllocationAmount());

        /*
         * If an inactive personal category with the same name exists,
         * reactivate that record instead of creating a duplicate.
         */

        List<Category> existingCategories =
                categoryRepository.findByUser_Email(email);

        Category target = existingCategories.stream()
                .filter(c -> c.getName().equalsIgnoreCase(name))
                .filter(c -> c.getStatus() == CategoryStatus.INACTIVE)
                .findFirst()
                .orElse(null);

        if (target == null) {

            target = new Category();
            target.setUser(user);
        }

        target.setName(name);
        target.setCategory(category.getCategory());
        target.setColorCode(category.getColorCode());
        target.setIcon(category.getIcon());
        target.setStatus(CategoryStatus.ACTIVE);

        // Allocation belongs to the category, not the budget.
        applyAllocationAmount(
                target,
                category.getAllocationAmount());

        return categoryRepository.save(target);
    }

    // --------------------------------------------------
    // UPDATE CATEGORY
    // --------------------------------------------------

    @Override
    public Category update(Long id, Category incoming) {

        String email = getCurrentUserEmail();

        User user = getCurrentUser(email);

        validateName(incoming.getName());

        validateAllocationAmount(incoming.getAllocationAmount());

        Category existing = categoryRepository
                .findByIdAndUser_Email(id, email)
                .orElse(null);

        boolean globalCategory = false;

        /*
         * If category is not owned by the user,
         * check whether it is a global category.
         */

        if (existing == null) {

            existing = categoryRepository.findByIdAndUserIsNull(id)
                    .orElseThrow(() ->
                            new ResourceNotFoundException("Category not found"));

            globalCategory = true;
        }

        if (existing.getStatus() != CategoryStatus.ACTIVE) {
            throw new ResourceNotFoundException("Category not found");
        }

        String oldName = existing.getName();
        String newName = incoming.getName().trim();

        Category target = existing;

        // ----------------------------------------------
        // GLOBAL CATEGORY: CREATE OR REUSE PERSONAL COPY
        // ----------------------------------------------

        if (globalCategory) {

            Long sourceId = existing.getId();

            List<Category> copies =
                    categoryRepository.findByUser_EmailAndSourceCategoryId(
                            email,
                            sourceId);

            // First try to find an active personal copy.
            target = copies.stream()
                    .filter(c -> c.getStatus() == CategoryStatus.ACTIVE)
                    .findFirst()
                    .orElse(null);

            // Otherwise reactivate an inactive personal copy.
            if (target == null) {

                target = copies.stream()
                        .filter(c -> c.getStatus() == CategoryStatus.INACTIVE)
                        .findFirst()
                        .orElse(null);
            }

            // If no copy exists, create a new personal copy.
            if (target == null) {

                target = new Category();

                target.setUser(user);
                target.setSourceCategoryId(sourceId);

                target.setName(existing.getName());
                target.setCategory(existing.getCategory());
                target.setColorCode(existing.getColorCode());
                target.setIcon(existing.getIcon());

                target.setAllocationAmount(
                        getAllocationAmount(existing));
            }
        }

        // ----------------------------------------------
        // DUPLICATE CHECK
        // ----------------------------------------------

        validateActiveDuplicate(
                newName,
                email,
                target.getId());

        String previousName = target.getName() != null
                ? target.getName()
                : oldName;

        // ----------------------------------------------
        // UPDATE CATEGORY FIELDS
        // ----------------------------------------------

        target.setName(newName);

        if (incoming.getCategory() != null) {
            target.setCategory(incoming.getCategory());
        }

        if (incoming.getColorCode() != null) {
            target.setColorCode(incoming.getColorCode());
        }

        if (incoming.getIcon() != null) {
            target.setIcon(incoming.getIcon());
        }

        if (incoming.getStatus() != null) {
            target.setStatus(incoming.getStatus());
        } else {
            target.setStatus(CategoryStatus.ACTIVE);
        }

        // ----------------------------------------------
        // UPDATE CATEGORY ALLOCATION
        // ----------------------------------------------

        /*
         * Allocation is independent of Budget.
         *
         * If the incoming allocation is null:
         * - Existing personal category keeps its current allocation.
         * - New personal copy keeps the global allocation.
         *
         * INCOME categories always get zero allocation.
         */

        if (incoming.getAllocationAmount() != null) {

            applyAllocationAmount(
                    target,
                    incoming.getAllocationAmount());

        } else {

            applyAllocationAmount(
                    target,
                    target.getAllocationAmount());
        }

        // ----------------------------------------------
        // SAVE CATEGORY
        // ----------------------------------------------

        Category saved = categoryRepository.save(target);

        /*
         * Update existing transaction category labels
         * for this user when the category name changes.
         *
         * Budget records are intentionally not modified.
         */

        if (previousName != null
                && !previousName.equalsIgnoreCase(newName)) {

            transactionRepository.updateCategoryNameForUser(
                    email,
                    previousName,
                    newName);
        }

        return saved;
    }

    // --------------------------------------------------
    // DELETE CATEGORY - SOFT DELETE
    // --------------------------------------------------

    @Override
    public void deleteById(Long id) {

        String email = getCurrentUserEmail();

        Category existing = categoryRepository
                .findByIdAndUser_Email(id, email)
                .orElse(null);

        /*
         * If the category is global, create or reuse
         * a personal copy and mark that copy inactive.
         */

        if (existing == null) {

            Category global = categoryRepository
                    .findByIdAndUserIsNull(id)
                    .orElseThrow(() ->
                            new ResourceNotFoundException("Category not found"));

            User user = getCurrentUser(email);

            List<Category> copies =
                    categoryRepository.findByUser_EmailAndSourceCategoryId(
                            email,
                            global.getId());

            existing = copies.stream()
                    .filter(c -> c.getStatus() == CategoryStatus.ACTIVE)
                    .findFirst()
                    .orElse(null);

            if (existing == null) {

                boolean alreadyDeleted = copies.stream()
                        .anyMatch(c ->
                                c.getStatus() == CategoryStatus.INACTIVE);

                if (alreadyDeleted) {
                    throw new IllegalArgumentException(
                            "Category is already deleted");
                }

                existing = new Category();

                existing.setUser(user);
                existing.setSourceCategoryId(global.getId());

                existing.setName(global.getName());
                existing.setCategory(global.getCategory());
                existing.setColorCode(global.getColorCode());
                existing.setIcon(global.getIcon());

                existing.setAllocationAmount(
                        getAllocationAmount(global));
            }
        }

        // Soft delete only. Never physically delete.
        existing.setStatus(CategoryStatus.INACTIVE);

        categoryRepository.save(existing);
    }
}