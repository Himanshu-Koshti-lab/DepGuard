package com.depguard.web;

import com.depguard.resolve.DepGuardException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns problems the person can act on into an answer the page can show. */
@RestControllerAdvice
public class ApiErrors {

    public record ErrorBody(String message) {}

    @ExceptionHandler(DepGuardException.class)
    public ResponseEntity<ErrorBody> handle(DepGuardException e) {
        return ResponseEntity.status(e.status()).body(new ErrorBody(e.getMessage()));
    }
}
