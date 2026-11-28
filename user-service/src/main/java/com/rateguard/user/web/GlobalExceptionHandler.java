package com.rateguard.user.web;

import com.rateguard.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(AuthService.EmailAlreadyUsedException.class)
    ResponseEntity<Map<String, Object>> conflict(HttpServletRequest r) {
        return body(HttpStatus.CONFLICT, "Email already registered", r);
    }

    @ExceptionHandler(AuthService.InvalidCredentialsException.class)
    ResponseEntity<Map<String, Object>> badCredentials(HttpServletRequest r) {
        return body(HttpStatus.UNAUTHORIZED, "Invalid credentials", r);
    }

    @ExceptionHandler(AuthService.UserNotFoundException.class)
    ResponseEntity<Map<String, Object>> notFound(HttpServletRequest r) {
        return body(HttpStatus.NOT_FOUND, "User not found", r);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, Object>> invalid(Exception e, HttpServletRequest r) {
        String msg = "Invalid request";
        if (e instanceof MethodArgumentNotValidException m && m.getBindingResult().getFieldError() != null) {
            var fe = m.getBindingResult().getFieldError();
            msg = fe.getField() + ": " + fe.getDefaultMessage();
        }
        return body(HttpStatus.BAD_REQUEST, msg, r);
    }

    private ResponseEntity<Map<String, Object>> body(HttpStatus s, String msg, HttpServletRequest r) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("timestamp", Instant.now().toString());
        b.put("status", s.value());
        b.put("error", s.getReasonPhrase());
        b.put("message", msg);
        b.put("path", r.getRequestURI());
        return ResponseEntity.status(s).body(b);
    }
}
