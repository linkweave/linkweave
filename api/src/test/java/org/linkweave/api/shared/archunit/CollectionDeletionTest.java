package org.linkweave.api.shared.archunit;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.linkweave.api.auth.UserService;
import org.linkweave.api.collection.CollectionRepo;
import org.linkweave.api.collection.CollectionService;

import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.targetOwner;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Keeps {@link CollectionService#deleteCollectionWithContents} the only way to delete
 * a collection.
 *
 * <p>A second copy of that cascade compiles and works until an entity with a foreign
 * key to {@code Collection} is added to one copy only. From then on, the other one
 * fails for every collection that holds such an entity.
 *
 * <p>That cascade skips the last-collection guard of
 * {@link CollectionService#deleteCollection}, so only the account delete, where no
 * collection has to remain, may call it from outside.
 *
 * <p>The rule on {@code CollectionRepo.remove} sees direct calls only. The compiler
 * records {@code collectionRepo::remove} as a method of {@code BaseRepo}, so a method
 * reference passes.
 */
@DisplayNameGeneration(ReplaceUnderscores.class)
class CollectionDeletionTest {

    @Test
    void only_CollectionService_may_remove_a_collection() {
        var rule = noClasses()
            .that()
            .doNotBelongToAnyOf(CollectionService.class)
            .should()
            .accessTargetWhere(
                targetOwner(equivalentTo(CollectionRepo.class))
                    .and(target(name("remove")))
                    .as("the target is CollectionRepo.remove"))
            .because("CollectionService.deleteCollectionWithContents also deletes everything that references"
                + " the collection");

        rule.check(ArchConst.APP_CLASSES);
    }

    @Test
    void only_UserService_may_bypass_the_last_collection_guard() {
        var rule = noClasses()
            .that()
            .doNotBelongToAnyOf(CollectionService.class, UserService.class)
            .should()
            .accessTargetWhere(
                targetOwner(equivalentTo(CollectionService.class))
                    .and(target(name("deleteCollectionWithContents")))
                    .as("the target is CollectionService.deleteCollectionWithContents"))
            .because("it can delete a user's last collection; use CollectionService.deleteCollection");

        rule.check(ArchConst.APP_CLASSES);
    }
}
