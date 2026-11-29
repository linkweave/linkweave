package org.linkweave.infrastructure.exceptionmapper;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.ClientWebApplicationException;
import org.junit.jupiter.api.Test;
import org.linkweave.infrastructure.errorhandling.json.AppFailureErrorJson;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class WebApplicationExceptionMapperITest {

    @Inject
    WebApplicationExceptionMapper mapper;

    @Test
    void shouldAnswerWithTheResponseTheExceptionCarries() {
        // ARRANGE
        var exception = new NotAllowedException("POST");

        // ACT
        Response response = mapper.toResponse(exception);

        // ASSERT
        assertThat(response.getStatus()).isEqualTo(405);
        assertThat(response.getHeaderString("Allow")).contains("POST");
    }

    @Test
    void shouldAnswerAFailedRestClientCallWithOurOwn500InsteadOfTheUpstreamStatus() {
        // ARRANGE
        WebApplicationException upstream404 = new ClientWebApplicationException(404);

        // ACT
        Response response = mapper.toResponse(upstream404);

        // ASSERT
        assertThat(response.getStatus())
            .as("an upstream 404 must not reach our client as our own 404; 502 would flip the frontend offline")
            .isEqualTo(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode());
        assertThat(response.getEntity())
            .isInstanceOfSatisfying(AppFailureErrorJson.class, body -> assertThat(body.getId()).isNotNull());
    }

    @Test
    void shouldAnswerA5xxExceptionThroughTheGenericMapperSoItIsLoggedAtError() {
        // ARRANGE
        var serverFailure = new InternalServerErrorException("thrown by a library");

        // ACT
        Response response = mapper.toResponse(serverFailure);

        // ASSERT
        assertThat(response.getStatus()).isEqualTo(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode());
        assertThat(response.getEntity())
            .as("the envelope with a failure id comes only from GenericExceptionMapper, which logs at ERROR")
            .isInstanceOfSatisfying(AppFailureErrorJson.class, body -> assertThat(body.getId()).isNotNull());
    }
}
