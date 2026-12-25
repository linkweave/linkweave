package org.linkweave.api.collection;

import java.time.OffsetDateTime;
import java.util.UUID;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.linkweave.api.shared.user.CurrentUserService;
import org.linkweave.api.shared.user.User;
import org.linkweave.api.testutil.fixture.FixtureService;
import org.linkweave.api.types.id.ID;
import org.linkweave.infrastructure.db.DatabaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class AutoProvisionITest {

    @Inject
    CollectionService collectionService;

    @Inject
    CollectionRepo collectionRepo;

    @Inject
    CollectionAccessRepo collectionAccessRepo;

    @Inject
    CurrentUserService currentUserService;

    @Inject
    DatabaseService databaseService;

    @Inject
    FixtureService fixtureService;

    @BeforeEach
    void resetDatabase() {
        databaseService.resetDatabase();
    }

    @Test
    @TestSecurity(
        user = "test@example.com",
        roles = { "BOOKMARK_WRITE" }
    )
    void shouldAutoProvisionDefaultCollectionForNewUser() {
        // ARRANGE
        User newuser = fixtureService.persistUser(userBuilder -> {
            UUID uuid = UUID.randomUUID();
            userBuilder
                .withEmail(uuid + "@example.com")
                .withVorname(uuid + "_vorname")
                .withNachname(uuid + "_nachname");
        });

        // ACT
        collectionService.getDefaultCollectionOrAutoprovision(newuser);

        // ASSERT
        var collections = collectionRepo.findByOwner(newuser.getId());
        Assertions.assertThat(collections).hasSize(1);
        var created = collections.getFirst();
        Assertions.assertThat(created.getName()).isEqualTo("My Bookmarks");
        Assertions.assertThat(created.getOwner().getId()).isEqualTo(newuser.getId());

        var accessList = collectionAccessRepo.findByUser(newuser.getId());
        Assertions.assertThat(accessList).hasSize(1);
        var access = accessList.getFirst();
        Assertions.assertThat(access.getRole()).isEqualTo(CollectionRole.OWNER);
        Assertions.assertThat(access.isDefault()).isTrue();
        Assertions.assertThat(access.getCollection().getId()).isEqualTo(created.getId());
    }

    @Test
    @TestSecurity(
        user = "test@example.com",
        roles = { "BOOKMARK_WRITE" }
    )
    void shouldNotCreateDuplicateCollectionsOnSecondProvision() {

        // ARRANGE
        User testusr = fixtureService.persistUser(userBuilder -> {
            UUID uuid = UUID.randomUUID();
            userBuilder
                .withEmail(uuid + "@example.com")
                .withVorname(uuid + "_vorname")
                .withNachname(uuid + "_nachname");
        });

        // ACT
        collectionService.getDefaultCollectionOrAutoprovision(testusr);
        collectionService.getDefaultCollectionOrAutoprovision(testusr);

        // ASSERT
        var collections = collectionRepo.findByOwner(testusr.getId());
        Assertions.assertThat(collections).hasSize(1);
        var created = collections.getFirst();
        Assertions.assertThat(created.getName()).isEqualTo("My Bookmarks");

        var accessList = collectionAccessRepo.findByUser(testusr.getId());
        Assertions.assertThat(accessList).hasSize(1);
        Assertions.assertThat(accessList.getFirst().getCollection().getId()).isEqualTo(created.getId());
    }

    @Test
    @TestSecurity(
        user = "test@example.com",
        roles = { "BOOKMARK_WRITE" }
    )
    void shouldPromoteOldestMembership_whenUserHasNoDefault() {
        // ARRANGE — a user who was only ever given access to other people's collections.
        User owner = persistUser();
        User member = persistUser();
        OffsetDateTime now = OffsetDateTime.now();
        var newerId = persistCollection("Newer", owner, now.minusDays(1));
        var olderId = persistCollection("Older", owner, now.minusDays(2));
        collectionService.shareWithUser(newerId, member.getEmail(), CollectionRole.MEMBER, owner);
        collectionService.shareWithUser(olderId, member.getEmail(), CollectionRole.MEMBER, owner);

        // ACT
        var first = collectionService.getDefaultCollectionOrAutoprovision(member);
        var second = collectionService.getDefaultCollectionOrAutoprovision(member);

        // ASSERT
        Assertions.assertThat(first.getId()).isEqualTo(olderId);
        Assertions.assertThat(second.getId()).isEqualTo(olderId);
        Assertions.assertThat(collectionRepo.findByOwner(member.getId())).isEmpty();
        Assertions.assertThat(collectionAccessRepo.findByUser(member.getId()))
            .hasSize(2)
            .filteredOn(CollectionAccess::isDefault)
            .singleElement()
            .satisfies(access -> {
                Assertions.assertThat(access.getCollection().getId()).isEqualTo(olderId);
                Assertions.assertThat(access.getRole()).isEqualTo(CollectionRole.MEMBER);
            });
    }

    private ID<Collection> persistCollection(String name, User owner, OffsetDateTime createdAt) {
        return fixtureService.persistCollection(collectionBuilder -> collectionBuilder
            .withName(name)
            .withOwner(owner)
            .withTimestampErstellt(createdAt)).getId();
    }

    private User persistUser() {
        UUID uuid = UUID.randomUUID();
        return fixtureService.persistUser(userBuilder -> userBuilder
            .withEmail(uuid + "@example.com")
            .withVorname(uuid + "_vorname")
            .withNachname(uuid + "_nachname"));
    }
}
