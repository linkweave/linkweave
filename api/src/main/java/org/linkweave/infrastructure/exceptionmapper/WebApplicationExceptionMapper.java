package org.linkweave.infrastructure.exceptionmapper;

import org.linkweave.infrastructure.i18n.translations.TL;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jboss.resteasy.reactive.ResteasyReactiveClientProblem;

/**
 * Routes JSON body failures to their dedicated mappers and answers every other
 * {@link WebApplicationException} with the response it carries (405 for a wrong
 * method, 415 for a wrong content type, ...), the way JAX-RS does without a mapper.
 *
 * <p>Rethrowing instead would hand the exception to Quarkus's last-resort error
 * handler, which answers 500 and logs it at ERROR. Then every scanner probe with a
 * wrong method becomes a Sentry issue.</p>
 *
 * <p>A {@link ResteasyReactiveClientProblem} is not passed through: it is a failed call
 * from one of our REST clients, and its response is the upstream's answer. Passing it
 * on would show an upstream status as our own, so it is rethrown and ends as a logged
 * 500.</p>
 */
@Provider
@Slf4j
@RequiredArgsConstructor
public class WebApplicationExceptionMapper implements ExceptionMapper<WebApplicationException> {
    private final TL tl;

    @Override
    public Response toResponse(
        WebApplicationException exception
    ) {
        if (exception.getCause() instanceof JsonMappingException jme) {
            return new JsonMappingExceptionMapper(tl).toResponse(jme);
        }
        if (exception.getCause() instanceof JsonParseException jpe) {
            return new JsonParseExceptionMapper(tl).toResponse(jpe);
        }
        if (exception instanceof ResteasyReactiveClientProblem) {
            throw exception;
        }

        LOG.debug("Request failed with HTTP {}: {}", exception.getResponse().getStatus(), exception.getMessage());
        return exception.getResponse();
    }
}
