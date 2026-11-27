package com.vinodai.qast.exception;

import com.vinodai.qast.api.dto.ErrorMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.GuardrailRefusalException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import software.amazon.awssdk.core.exception.SdkException;
import tools.jackson.core.JacksonException;

import java.util.stream.Collectors;

@RestControllerAdvice
public class AiExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(AiExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorMessage> handleValidation(MethodArgumentNotValidException exception) {
        String details = exception.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> fieldError.getField() + ": " + fieldError.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        return error(HttpStatus.BAD_REQUEST, details.isEmpty() ? "Request validation failed." : details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorMessage> handleUnreadableBody(HttpMessageNotReadableException exception) {
        return error(HttpStatus.BAD_REQUEST, "Request body is missing or invalid.");
    }

    @ExceptionHandler(JacksonException.class)
    public ResponseEntity<ErrorMessage> handleModelResponse(JacksonException exception) {
        logger.error("Failed to parse model response", exception);
        return error(HttpStatus.BAD_GATEWAY, "The model returned an invalid response.");
    }

    @ExceptionHandler(InvalidModelResponseException.class)
    public ResponseEntity<ErrorMessage> handleMissingModelResponse(InvalidModelResponseException exception) {
        logger.error("Model returned no structured response", exception);
        return error(HttpStatus.BAD_GATEWAY, "The model returned an invalid response.");
    }

    @ExceptionHandler(SdkException.class)
    public ResponseEntity<ErrorMessage> handleAwsFailure(SdkException exception) {
        logger.error("AWS service request failed", exception);
        return error(HttpStatus.BAD_GATEWAY, "The upstream AWS service failed.");
    }

    @ExceptionHandler(GuardrailBlockedException.class)
    public ResponseEntity<ErrorMessage> handleGuardrailBlocked(GuardrailBlockedException exception) {
        return error(HttpStatus.UNPROCESSABLE_CONTENT, exception.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorMessage> handleUnexpected(Exception exception) {
        if (exception instanceof ErrorResponse springError) {
            return ResponseEntity.status(springError.getStatusCode())
                    .headers(springError.getHeaders())
                    .body(new ErrorMessage("The request could not be processed."));
        }
        logger.error("Unexpected request failure", exception);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred.");
    }

    private ResponseEntity<ErrorMessage> error(HttpStatusCode status, String message) {
        return ResponseEntity.status(status).body(new ErrorMessage(message));
    }
}
