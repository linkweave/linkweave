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
 * method, 406 for an unsupported Accept, 415 for a wrong content type, ...), the way
 * JAX-RS does without a mapper.
 *
 * <p>Rethrowing instead would hand the exception to Quarkus's last-resort error
 * handler, which answers 500 and logs it at ERROR. Then every scanner probe with a
 * wrong method becomes a Sentry issue.</p>
 *
 * <p>The responses passed through carry no body, unlike the {@code AppFailureErrorJson}
 * envelope the {@code App*} exceptions get. Application code therefore throws the
 * {@code App*} exceptions, not {@link WebApplicationException} subclasses.
 * {@link jakarta.ws.rs.NotFoundException} is the exception: {@link NotFoundExceptionMapper}
 * gives it the envelope.</p>
 *
 * <p>A {@link ResteasyReactiveClientProblem} is not passed through: it is a failed call
 * from one of our REST clients, and its response is the upstream's answer. Passing it
 * on would show an upstream status as our own, so {@link GenericExceptionMapper}
 * answers it like any other unexpected failure: a 500 with a failure id, logged at
 * ERROR with the stack trace. Not a 502: the frontend reads 502 as "server
 * unreachable" and switches to its offline cache.</p>
 *
 * <p>An exception that carries a 5xx is a server failure, not a client error, so it
 * goes to {@link GenericExceptionMapper} as well. Passed through, it would reach the
 * logs only at DEBUG and never reach Sentry.</p>
 */
@Provider
@Slf4j
@RequiredArgsConstructor
public class WebApplicationExceptionMapper implements ExceptionMapper<WebApplicationException> {
    private final TL tl;
    private final GenericExceptionMapper genericExceptionMapper;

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
        int status = exception.getResponse().getStatus();
        if (exception instanceof ResteasyReactiveClientProblem || status >= 500) {
            return genericExceptionMapper.toResponse(exception);
        }

        LOG.debug("Request failed with HTTP {}: {}", status, exception.getMessage());
        return exception.getResponse();
    }
}
