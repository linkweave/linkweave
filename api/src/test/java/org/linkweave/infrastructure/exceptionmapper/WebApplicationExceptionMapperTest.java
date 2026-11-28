package org.linkweave.infrastructure.exceptionmapper;

import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.ClientWebApplicationException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebApplicationExceptionMapperTest {

    // The JSON branches are the only ones that use TL; these cases never reach them.
    private final WebApplicationExceptionMapper mapper = new WebApplicationExceptionMapper(null);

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
    void shouldRethrowAFailedRestClientCallInsteadOfPassingOnTheUpstreamStatus() {
        // ARRANGE
        WebApplicationException upstream404 = new ClientWebApplicationException(404);

        // ACT + ASSERT
        assertThatThrownBy(() -> mapper.toResponse(upstream404)).isSameAs(upstream404);
    }
}
