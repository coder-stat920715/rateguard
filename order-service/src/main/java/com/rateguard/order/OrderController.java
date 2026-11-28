package com.rateguard.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A user only ever sees their own orders; the owner comes from the verified JWT, never from the request. */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    public record CreateOrderRequest(@NotBlank @Size(max = 200) String description,
                                     @Positive long amountCents,
                                     @Pattern(regexp = "[A-Z]{3}", message = "currency must be a 3-letter ISO code") String currency) {
    }

    public record OrderResponse(UUID id, String description, long amountCents, String currency, String status, Instant createdAt) {
        static OrderResponse from(Order o) {
            return new OrderResponse(o.getId(), o.getDescription(), o.getAmountCents(), o.getCurrency(), o.getStatus(), o.getCreatedAt());
        }
    }

    private final OrderRepository orders;
    private final Clock clock;

    public OrderController(OrderRepository orders, Clock clock) {
        this.orders = orders;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> create(@Valid @RequestBody CreateOrderRequest request, @AuthenticationPrincipal Jwt jwt) {
        String tenant = jwt.getClaimAsString("tenant") == null ? "default" : jwt.getClaimAsString("tenant");
        Order saved = orders.save(new Order(jwt.getSubject(), tenant, request.description(), request.amountCents(), request.currency(), clock.instant()));
        return ResponseEntity.created(URI.create("/api/orders/" + saved.getId())).body(OrderResponse.from(saved));
    }

    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return orders.findByIdAndUserId(id, jwt.getSubject()).map(OrderResponse::from)
                .orElseThrow(() -> new NoSuchElementException("order " + id));   // someone else's order looks exactly like a missing one
    }

    @GetMapping
    public List<OrderResponse> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                                    @AuthenticationPrincipal Jwt jwt) {
        return orders.findByUserIdOrderByCreatedAtDesc(jwt.getSubject(), PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), 100)))
                .stream().map(OrderResponse::from).toList();
    }
}
