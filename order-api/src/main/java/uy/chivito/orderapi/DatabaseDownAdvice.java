package uy.chivito.orderapi;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** PostgreSQL is unreachable: 503, "try again later", not 500, "the code is broken". */
@RestControllerAdvice
class DatabaseDownAdvice {

    private static final Logger log = LoggerFactory.getLogger(DatabaseDownAdvice.class);

    @ExceptionHandler
    void databaseDown(DataAccessResourceFailureException e, HttpServletResponse response) throws IOException {
        log.warn("Database unavailable: {}", e.getMessage());
        // sendError keeps Spring Boot's usual error body
        response.sendError(HttpStatus.SERVICE_UNAVAILABLE.value());
    }
}
