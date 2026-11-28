package com.rateguard.apigateway.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.apigateway.security.ErrorResponses;
import com.rateguard.common.web.TrustedHeaders;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.channels.UnresolvedAddressException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import reactor.core.publisher.Mono;

/** Maps routing failures (downstream down / slow / unknown route) to the standard JSON error body. */
@Component
@Order(-2)
public class JsonErrorWebExceptionHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(JsonErrorWebExceptionHandler.class);

    private final ObjectMapper mapper;

    public JsonErrorWebExceptionHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        HttpStatus status;
        String message;
        if (hasCause(ex, TimeoutException.class, "io.netty.handler.timeout.ReadTimeoutException",
                "io.netty.channel.ConnectTimeoutException")) {
            status = HttpStatus.GATEWAY_TIMEOUT;
            message = "Downstream service timed out";
        } else if (hasCause(ex, ConnectException.class, UnknownHostException.class, UnresolvedAddressException.class)) {
            status = HttpStatus.SERVICE_UNAVAILABLE;
            message = "Downstream service unavailable";
        } else if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode code = rse.getStatusCode();
            status = HttpStatus.resolve(code.value()) != null ? HttpStatus.valueOf(code.value()) : HttpStatus.INTERNAL_SERVER_ERROR;
            message = status == HttpStatus.NOT_FOUND ? "No route found"
                    : status.is5xxServerError() ? "Gateway error" : status.getReasonPhrase();
        } else {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
            message = "Internal gateway error";
        }
        if (status.is5xxServerError()) {
            log.warn("Gateway error {} path={} correlationId={} cause={}", status.value(),
                    exchange.getRequest().getPath().value(),
                    exchange.getRequest().getHeaders().getFirst(TrustedHeaders.CORRELATION_ID),
                    ex.getClass().getSimpleName());
        }
        return ErrorResponses.write(exchange, mapper, status, message);
    }

    private static boolean hasCause(Throwable t, Object... types) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            for (Object type : types) {
                if (type instanceof Class<?> k && k.isInstance(c)) {
                    return true;
                }
                if (type instanceof String name && c.getClass().getName().equals(name)) {
                    return true;
                }
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return false;
    }
}
