package com.rateguard.apigateway.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Writes the platform-standard JSON error body. Messages are intentionally generic. */
public final class ErrorResponses {

    private ErrorResponses() {
    }

    public static Mono<Void> write(ServerWebExchange exchange, ObjectMapper mapper, HttpStatus status, String message) {
        return write(exchange, mapper, status, message, Map.of(), Map.of());
    }

    /** @param extraFields appended to the standard fields (e.g. retryAfterSeconds); @param headers added to the response */
    public static Mono<Void> write(ServerWebExchange exchange, ObjectMapper mapper, HttpStatus status, String message,
                                   Map<String, Object> extraFields, Map<String, String> headers) {
        ServerHttpResponse res = exchange.getResponse();
        if (res.isCommitted()) {
            return Mono.empty();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("error", status.getReasonPhrase());
        body.put("message", message);
        body.put("path", exchange.getRequest().getPath().value());
        body.putAll(extraFields);
        byte[] bytes;
        try {
            bytes = mapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = "{\"status\":500,\"error\":\"Internal Server Error\"}".getBytes(StandardCharsets.UTF_8);
        }
        res.setStatusCode(status);
        res.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) {
            res.getHeaders().set("WWW-Authenticate", "Bearer");
        }
        headers.forEach((k, v) -> res.getHeaders().set(k, v));
        byte[] payload = bytes;
        return res.writeWith(Mono.fromSupplier(() -> res.bufferFactory().wrap(payload)));
    }
}
