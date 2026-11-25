package com.vinodai.qast.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiExceptionHandlerTests {

    @Test
    void preservesSpringStatusWithoutExposingExceptionDetails() {
        var exception = new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "internal detail");

        var response = new AiExceptionHandler().handleUnexpected(exception);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals("The request could not be processed.", response.getBody().error());
    }
}
