package com.vinodai.qast.exception;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class AiExceptionHandler{

    @ExceptionHandler(Exception.class)
    public String handleAiException(Exception e) {
        return "An error occurred while processing the request: " + e.getMessage();
    }
}
