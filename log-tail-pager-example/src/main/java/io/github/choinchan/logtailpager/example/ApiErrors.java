package io.github.choinchan.logtailpager.example;

import io.github.choinchan.logtailpager.LogChangedException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
class ApiErrors {

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(UnknownLogException.class)
    ResponseEntity<Map<String, String>> unknown(UnknownLogException e) {
        log.info("log request refused status=404 reason=NOT_OFFERED");
        return reply(HttpStatus.NOT_FOUND, "NOT_OFFERED", e.getMessage());
    }

    /** The log was rotated or truncated since the cursor was made: the client should reload the first page. */
    @ExceptionHandler(LogChangedException.class)
    ResponseEntity<Map<String, String>> changed(LogChangedException e) {
        return reply(HttpStatus.CONFLICT, e.reason().name(), "the log changed; start again without 'before'");
    }

    @ExceptionHandler({IllegalArgumentException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, String>> bad(Exception e) {
        // the message can quote what the caller sent
        log.info("log request refused status=400 error={}", e.getClass().getSimpleName());
        return reply(HttpStatus.BAD_REQUEST, "BAD_REQUEST", String.valueOf(e.getMessage()));
    }

    private static ResponseEntity<Map<String, String>> reply(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }
}
