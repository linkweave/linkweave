package org.linkweave.api.collection;

import java.util.UUID;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.linkweave.api.shared.user.User;
import org.linkweave.api.testutil.fixture.FixtureService;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
@TestSecurity(user = "test@example.com", roles = {"BOOKMARK_WRITE"})
class CollectionDeleteDefaultITest {

    @Inject
    CollectionService collectionService;

    @Inject
    CollectionRepo collectionRepo;

    @Inject
    CollectionAccessRepo collectionAccessRepo;

    @Inject
    FixtureService fixtureService;

    @Test
    void shouldGiveMemberNewDefault_whenOwnerDeletesTheirDefaultCollection() {
        // ARRANGE
        User owner = persistUser("Owner");
        User member = persistUser("Member");
        collectionService.getDefaultCollectionOrAutoprovision(owner);
        var ownId = collectionService.getDefaultCollectionOrAutoprovision(member).getId();
        var sharedId = collectionService.createCollection("Shared", owner).getId();
        collectionService.shareWithUser(sharedId, member.getEmail(), CollectionRole.MEMBER, owner);
        collectionService.setDefaultCollection(sharedId, member);

        // ACT
        collectionService.deleteCollection(sharedId, owner);

        // ASSERT
        assertThat(collectionRepo.findDefaultByUser(member.getId()))
            .map(Collection::getId)
            .contains(ownId);
        // The lookup behind /auth/me finds that default instead of provisioning another collection.
        assertThat(collectionService.getDefaultCollectionOrAutoprovision(member).getId()).isEqualTo(ownId);
        assertThat(collectionRepo.findByOwner(member.getId())).hasSize(1);
    }

    @Test
    void shouldProvisionAccessibleDefault_whenMemberHasNoOtherCollection() {
        // ARRANGE
        User owner = persistUser("Owner");
        User member = persistUser("Member");
        collectionService.getDefaultCollectionOrAutoprovision(owner);
        var sharedId = collectionService.createCollection("Shared", owner).getId();
        collectionService.shareWithUser(sharedId, member.getEmail(), CollectionRole.MEMBER, owner);
        collectionService.setDefaultCollection(sharedId, member);

        // ACT
        collectionService.deleteCollection(sharedId, owner);

        // ASSERT
        assertThat(collectionAccessRepo.findByUser(member.getId())).isEmpty();
        var provisionedId = collectionService.getDefaultCollectionOrAutoprovision(member).getId();
        assertThat(collectionRepo.findDefaultByUser(member.getId()))
            .map(Collection::getId)
            .contains(provisionedId);
    }

    private User persistUser(String vorname) {
        return fixtureService.persistUser(b -> b
            .withEmail(UUID.randomUUID() + "@example.com")
            .withVorname(vorname)
            .withNachname("User")
        );
    }
}
