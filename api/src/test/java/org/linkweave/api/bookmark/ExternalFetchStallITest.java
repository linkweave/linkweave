package org.linkweave.api.bookmark;

import java.net.URL;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.security.TestSecurity;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linkweave.api.autotag.StalledModelTestProfile;
import org.linkweave.api.collection.Collection;
import org.linkweave.api.collection.favicon.FaviconFetcherService;
import org.linkweave.api.screenshot.ScreenshotCapturer;
import org.linkweave.api.screenshot.ScreenshotFetcherService;
import org.linkweave.api.testutil.fixture.FixtureService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A slow third-party host or screenshot sidecar must not hold pooled database
 * connections, or enough of them block every other request.
 *
 * <p>The pool has two connections here ({@link StalledModelTestProfile}), so four
 * hanging fetches starve it if each one keeps a connection.
 */
@QuarkusTest
@TestProfile(StalledModelTestProfile.class)
@TestSecurity(user = "test@example.com", roles = {"BOOKMARK_READ", "BOOKMARK_WRITE"})
class ExternalFetchStallITest {

    private static final int CONCURRENT_FETCHES = 4;
    private static final Duration SAVE_BUDGET = Duration.ofSeconds(10);

    @Inject
    FixtureService fixtureService;

    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger inFlight = new AtomicInteger();
    private ExecutorService callers;

    @BeforeEach
    void installStalledFetchers() {
        QuarkusMock.installMockForType(new FaviconFetcherService(null) {
            @Override
            public @NonNull Optional<FetchedFavicon> fetchFor(@NonNull URL bookmarkUrl) {
                stall();
                return Optional.empty();
            }
        }, FaviconFetcherService.class);
        QuarkusMock.installMockForType(new ScreenshotFetcherService(null, null) {
            @Override
            public @NonNull Optional<ScreenshotCapturer.CapturedPage> fetchFor(@NonNull URL pageUrl) {
                stall();
                return Optional.empty();
            }
        }, ScreenshotFetcherService.class);
        callers = Executors.newFixedThreadPool(CONCURRENT_FETCHES);
    }

    @AfterEach
    void releaseStalledFetchers() throws InterruptedException {
        release.countDown();
        callers.shutdown();
        assertThat(callers.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void shouldSaveBookmarkWhileFaviconFetchesAreStalled() throws Exception {
        assertSaveUnaffectedBy(path -> RestAssured.get(path + "/favicon"));
    }

    @Test
    void shouldSaveBookmarkWhileScreenshotRefreshesAreStalled() throws Exception {
        assertSaveUnaffectedBy(path -> RestAssured.post(path + "/screenshot/refresh"));
    }

    private void assertSaveUnaffectedBy(Consumer<String> slowRequest) throws Exception {
        // ARRANGE
        Collection collection = fixtureService.createTestCollection();
        UUID collectionId = collection.getId().getUUID();
        for (int i = 0; i < CONCURRENT_FETCHES; i++) {
            // A host of its own, so that no cached entry answers the request.
            String url = "https://" + UUID.randomUUID() + ".example.com/";
            Bookmark bookmark = fixtureService.persistBookmark(b -> b
                .withCollection(collection).withTitle("Slow").withUrl(url));
            String path = "/collections/" + collectionId + "/bookmarks/" + bookmark.getId().getUUID();
            callers.submit(() -> slowRequest.accept(path));
        }
        awaitStalledFetches();
        assertThat(inFlight.get()).as("requests waiting for the external fetch").isEqualTo(CONCURRENT_FETCHES);

        // ACT
        long startedAt = System.nanoTime();
        RestAssured.given()
            .contentType(ContentType.JSON)
            .body("""
                {"collectionId":"%s","title":"Saved during a stall","url":"https://example.com/saved"}
                """.formatted(collectionId))
            .post("/bookmarks")
            // ASSERT
            .then()
            .statusCode(200);
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(SAVE_BUDGET);
        assertThat(inFlight.get()).as("fetches still stalled after the save").isEqualTo(CONCURRENT_FETCHES);
    }

    private void awaitStalledFetches() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && inFlight.get() < CONCURRENT_FETCHES) {
            Thread.sleep(25);
        }
    }

    private void stall() {
        inFlight.incrementAndGet();
        try {
            release.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } finally {
            inFlight.decrementAndGet();
        }
    }
}
