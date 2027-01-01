
package com.unnati.fintrack.services.impl;

import java.util.HashSet;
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
import com.unnati.fintrack.repository.BudgetRepository;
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
    private final BudgetRepository budgetRepository;

    public CategoryServiceImpl(
            CategoryRepository categoryRepository,
            UserService userService,
            TransactionRepository transactionRepository,
            BudgetRepository budgetRepository) {

        this.categoryRepository = categoryRepository;
        this.userService = userService;
        this.transactionRepository = transactionRepository;
        this.budgetRepository = budgetRepository;
    }

    // Get authenticated user's email.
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

    // Get current user.
    private User getCurrentUser(String email) {

        return userService.findByEmail(email)
                .orElseThrow(() ->
                        new ResourceNotFoundException("User not found"));
    }

    // Validate category name.
    private void validateName(String name) {

        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "Category name is required");
        }
    }

    /*
     * Duplicate validation:
     * Only ACTIVE categories belonging to the current user
     * are considered duplicates.
     *
     * INACTIVE categories can have their names reused.
     */
    private void validateDuplicateName(
            String name,
            String email,
            Long excludedId) {

        boolean duplicate;

        if (excludedId == null) {

            duplicate = categoryRepository
                    .existsByNameIgnoreCaseAndUser_EmailAndStatus(
                            name.trim(),
                            email,
                            CategoryStatus.ACTIVE
                    );

        } else {

            duplicate = categoryRepository
                    .existsByNameIgnoreCaseAndUser_EmailAndIdNotAndStatus(
                            name.trim(),
                            email,
                            excludedId,
                            CategoryStatus.ACTIVE
                    );
        }

        if (duplicate) {
            throw new IllegalArgumentException(
                    "You already have an active category with this name");
        }
    }

    // GET ALL
    // Return active user-owned categories and active global categories.
    // Hide global categories when the user has a personal copy,
    // including an inactive copy.
    @Override
    @Transactional(readOnly = true)
    public List<Category> findAll() {

        String email = getCurrentUserEmail();

        List<Category> all =
                categoryRepository.findByUser_EmailOrUserIsNull(email);

        Set<Long> copiedSourceIds = all.stream()
                .filter(category -> category.getUser() != null)
                .map(Category::getSourceCategoryId)
                .filter(id -> id != null)
                .collect(Collectors.toCollection(HashSet::new));

        return all.stream()
                .filter(category ->
                        category.getStatus() == CategoryStatus.ACTIVE)
                .filter(category ->
                        category.getUser() != null
                        || !copiedSourceIds.contains(category.getId()))
                .collect(Collectors.toList());
    }

    // GET BY ID
    // Allow access to own categories and global categories.
    @Override
    @Transactional(readOnly = true)
    public Category findById(Long id) {

        String email = getCurrentUserEmail();

        return categoryRepository.findByIdAndUser_Email(id, email)
                .or(() -> categoryRepository.findByIdAndUserIsNull(id))
                .orElseThrow(() ->
                        new ResourceNotFoundException("Category not found"));
    }

    // CREATE CATEGORY
    @Override
    public Category save(Category category) {

        if (category == null) {
            throw new IllegalArgumentException(
                    "Category data is required");
        }

        String email = getCurrentUserEmail();
        User user = getCurrentUser(email);

        validateName(category.getName());

        String name = category.getName().trim();

        // Only ACTIVE categories block reuse of a name.
        validateDuplicateName(name, email, null);

        category.setId(null);
        category.setName(name);
        category.setUser(user);
        category.setSourceCategoryId(null);
        category.setStatus(CategoryStatus.ACTIVE);

        return categoryRepository.save(category);
    }

    // UPDATE CATEGORY
    //
    // Own category:
    // Update the existing user-owned category.
    //
    // Global category:
    // Create or update a personal copy for the authenticated user.
    @Override
    public Category update(Long id, Category incoming) {

        if (incoming == null) {
            throw new IllegalArgumentException(
                    "Category data is required");
        }

        String email = getCurrentUserEmail();
        User user = getCurrentUser(email);

        validateName(incoming.getName());

        String newName = incoming.getName().trim();

        Category existing = categoryRepository
                .findByIdAndUser_Email(id, email)
                .orElse(null);

        boolean isGlobalCategory = false;

        if (existing == null) {

            existing = categoryRepository.findByIdAndUserIsNull(id)
                    .orElseThrow(() ->
                            new ResourceNotFoundException(
                                    "Category not found"));

            isGlobalCategory = true;
        }

        String previousUserCategoryName = existing.getName();

        Category target = existing;

        // Never modify a shared global category directly.
        if (isGlobalCategory) {

            Long sourceId = existing.getId();

            List<Category> copies =
                    categoryRepository.findByUser_EmailAndSourceCategoryId(
                            email,
                            sourceId
                    );

            if (!copies.isEmpty()) {

                target = copies.get(0);

            } else {

                target = new Category();

                target.setUser(user);
                target.setSourceCategoryId(sourceId);
                target.setName(existing.getName());
                target.setCategory(existing.getCategory());
                target.setColorCode(existing.getColorCode());
                target.setIcon(existing.getIcon());
                target.setStatus(CategoryStatus.ACTIVE);
            }
        }

        // Ignore the current category's own ID.
        // Other ACTIVE categories with the same name are rejected.
        validateDuplicateName(
                newName,
                email,
                target.getId()
        );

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

        // Editing an inactive category reactivates it.
        target.setStatus(
                incoming.getStatus() != null
                        ? incoming.getStatus()
                        : CategoryStatus.ACTIVE
        );

        Category saved = categoryRepository.save(target);

        // Update only this user's transactions and budgets
        // when an existing personal category is renamed.
        if (!isGlobalCategory
                && !previousUserCategoryName.equalsIgnoreCase(newName)) {

            transactionRepository.updateCategoryNameForUser(
                    email,
                    previousUserCategoryName,
                    newName
            );

            budgetRepository.updateCategoryNameForUser(
                    email,
                    previousUserCategoryName,
                    newName
            );
        }

        return saved;
    }

    // DELETE CATEGORY
    //
    // User-owned category:
    // Mark inactive instead of physically deleting it.
    //
    // Global category:
    // Create or update an inactive personal copy to hide it
    // only for the authenticated user.
    @Override
    public void deleteById(Long id) {

        String email = getCurrentUserEmail();
        User user = getCurrentUser(email);

        // First check for a user-owned category.
        Category existing = categoryRepository
                .findByIdAndUser_Email(id, email)
                .orElse(null);

        if (existing != null) {

            existing.setStatus(CategoryStatus.INACTIVE);
            categoryRepository.save(existing);
            return;
        }

        // Otherwise, check for a global category.
        Category globalCategory = categoryRepository
                .findByIdAndUserIsNull(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Category not found"));

        // Find the user's existing personal copy, if any.
        List<Category> copies =
                categoryRepository.findByUser_EmailAndSourceCategoryId(
                        email,
                        globalCategory.getId()
                );

        if (!copies.isEmpty()) {

            Category personalCopy = copies.get(0);
            personalCopy.setStatus(CategoryStatus.INACTIVE);

            categoryRepository.save(personalCopy);

        } else {

            // Create an inactive personal copy to hide the global category.
            Category hiddenCategory = new Category();

            hiddenCategory.setUser(user);
            hiddenCategory.setSourceCategoryId(globalCategory.getId());
            hiddenCategory.setName(globalCategory.getName());
            hiddenCategory.setCategory(globalCategory.getCategory());
            hiddenCategory.setColorCode(globalCategory.getColorCode());
            hiddenCategory.setIcon(globalCategory.getIcon());
            hiddenCategory.setStatus(CategoryStatus.INACTIVE);

            categoryRepository.save(hiddenCategory);
        }
    }
}
