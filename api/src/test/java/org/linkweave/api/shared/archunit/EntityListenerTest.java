package org.linkweave.api.shared.archunit;

import java.lang.annotation.Annotation;
import java.util.Set;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreRemove;
import jakarta.persistence.PreUpdate;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.linkweave.api.shared.user.CurrentUserService;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.targetOwner;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.linkweave.api.shared.archunit.LayeringTest.REPOSITORY;

/**
 * Keeps JPA lifecycle callbacks off the session that is flushing (NFR-033, BR-113-1).
 *
 * <p>Hibernate ORM 7 tolerates such a call. ORM 8 throws "Session method called
 * from entity lifecycle callback". So on ORM 7 no behavioural test can tell a safe
 * callback from an unsafe one.
 *
 * <p>The rules see direct use only. A callback that reaches the session through
 * another service passes them.
 */
@DisplayNameGeneration(ReplaceUnderscores.class)
class EntityListenerTest {

    private static final Set<Class<? extends Annotation>> LIFECYCLE_ANNOTATIONS = Set.of(
        PrePersist.class,
        PreUpdate.class,
        PreRemove.class,
        PostPersist.class,
        PostUpdate.class,
        PostRemove.class,
        PostLoad.class
    );

    private static final DescribedPredicate<JavaClass> DECLARE_A_LIFECYCLE_CALLBACK = describe(
        "declare a JPA lifecycle callback",
        javaClass -> javaClass.getMethods().stream()
            .anyMatch(method -> LIFECYCLE_ANNOTATIONS.stream().anyMatch(method::isAnnotatedWith))
    );

    private static final DescribedPredicate<JavaClass> DATABASE_ACCESS =
        REPOSITORY
            .or(resideInAPackage("org.linkweave.infrastructure.db.."))
            .or(assignableTo(EntityManager.class))
            .as("give access to the database");

    @Test
    void lifecycle_callbacks_must_not_use_the_database_directly() {
        var rule = noClasses()
            .that(DECLARE_A_LIFECYCLE_CALLBACK)
            .should()
            .dependOnClassesThat(DATABASE_ACCESS)
            .because("Hibernate ORM 8 rejects calls on the flushing session from a lifecycle callback");

        rule.check(ArchConst.APP_CLASSES);
    }

    @Test
    void lifecycle_callbacks_must_only_ask_for_the_current_user_id() {
        var rule = noClasses()
            .that(DECLARE_A_LIFECYCLE_CALLBACK)
            .should()
            .accessTargetWhere(
                targetOwner(assignableTo(CurrentUserService.class))
                    .and(target(not(name("currentUserID"))))
                    .as("the target is a CurrentUserService method other than currentUserID()"))
            .because("only currentUserID() is sure to stay off the flushing session: its lookup runs in a"
                + " transaction of its own, while currentUserRef(), currentUser() and, for the system"
                + " administrator, currentUserName() use the session of the caller");

        rule.check(ArchConst.APP_CLASSES);
    }
}
