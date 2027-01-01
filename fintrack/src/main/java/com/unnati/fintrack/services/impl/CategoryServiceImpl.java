
package com.unnati.fintrack.services.impl;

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

    private void validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "Category name is required");
        }
    }

    private Category findOwnedCategory(Long id, String email) {
        return categoryRepository.findByIdAndUser_Email(id, email)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Category not found"));
    }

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

    // GET ALL: Return active global and active user categories.
    // Only active personal copies hide their corresponding global category.
    @Override
    @Transactional(readOnly = true)
    public List<Category> findAll() {

        String email = getCurrentUserEmail();

        List<Category> all =
                categoryRepository.findByUser_EmailOrUserIsNull(email);

        Set<Long> activeCopiedSourceIds = all.stream()
                .filter(category -> category.getUser() != null)
                .filter(category ->
                        category.getStatus() == CategoryStatus.ACTIVE)
                .map(Category::getSourceCategoryId)
                .filter(id -> id != null)
                .collect(Collectors.toSet());

        return all.stream()
                .filter(category ->
                        category.getStatus() == CategoryStatus.ACTIVE)
                .filter(category ->
                        category.getUser() != null
                        || !activeCopiedSourceIds.contains(category.getId()))
                .collect(Collectors.toList());
    }

    // GET BY ID: Only active owned or global categories.
    @Override
    @Transactional(readOnly = true)
    public Category findById(Long id) {

        String email = getCurrentUserEmail();

        Category category = categoryRepository.findByIdAndUser_Email(id, email)
                .or(() -> categoryRepository.findByIdAndUserIsNull(id))
                .orElseThrow(() ->
                        new ResourceNotFoundException("Category not found"));

        if (category.getStatus() != CategoryStatus.ACTIVE) {
            throw new ResourceNotFoundException("Category not found");
        }

        return category;
    }

    // CREATE: Reuse an inactive category record with the same name.
    @Override
    public Category save(Category category) {

        String email = getCurrentUserEmail();
        User user = getCurrentUser(email);

        validateName(category.getName());

        String name = category.getName().trim();

        validateActiveDuplicate(name, email, null);

        // Reactivate an inactive category instead of creating duplicates.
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

        return categoryRepository.save(target);
    }

    // UPDATE: Update owned category or create a personal copy of a global one.
    @Override
    public Category update(Long id, Category incoming) {

        String email = getCurrentUserEmail();
        User user = getCurrentUser(email);

        validateName(incoming.getName());

        Category existing = categoryRepository
                .findByIdAndUser_Email(id, email)
                .orElse(null);

        boolean globalCategory = false;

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

        if (globalCategory) {

            Long sourceId = existing.getId();

            List<Category> copies =
                    categoryRepository.findByUser_EmailAndSourceCategoryId(
                            email, sourceId);

            target = copies.stream()
                    .filter(c -> c.getStatus() == CategoryStatus.ACTIVE)
                    .findFirst()
                    .orElse(null);

            if (target == null) {
                target = copies.stream()
                        .filter(c -> c.getStatus() == CategoryStatus.INACTIVE)
                        .findFirst()
                        .orElse(null);
            }

            if (target == null) {
                target = new Category();
                target.setUser(user);
                target.setSourceCategoryId(sourceId);
            }
        }

        validateActiveDuplicate(newName, email, target.getId());

        String previousName = target.getName() != null
                ? target.getName()
                : oldName;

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

        Category saved = categoryRepository.save(target);

        // Keep the user's transaction and budget category names synchronized.
        transactionRepository.updateCategoryNameForUser(
                email, previousName, newName);

        budgetRepository.updateCategoryNameForUser(
                email, previousName, newName);

        return saved;
    }

    // DELETE: Soft-delete only the user's category.
    @Override
    public void deleteById(Long id) {

        String email = getCurrentUserEmail();

        Category existing = categoryRepository
                .findByIdAndUser_Email(id, email)
                .orElse(null);

        if (existing == null) {

            Category global = categoryRepository.findByIdAndUserIsNull(id)
                    .orElseThrow(() ->
                            new ResourceNotFoundException("Category not found"));

            User user = getCurrentUser(email);

            List<Category> copies =
                    categoryRepository.findByUser_EmailAndSourceCategoryId(
                            email, global.getId());

            existing = copies.stream()
                    .filter(c -> c.getStatus() == CategoryStatus.ACTIVE)
                    .findFirst()
                    .orElse(null);

            if (existing == null) {
                if (copies.stream().anyMatch(
                        c -> c.getStatus() == CategoryStatus.INACTIVE)) {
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
            }
        }

        existing.setStatus(CategoryStatus.INACTIVE);
        categoryRepository.save(existing);
    }
}
