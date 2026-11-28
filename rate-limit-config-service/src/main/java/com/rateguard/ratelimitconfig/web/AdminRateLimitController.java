package com.rateguard.ratelimitconfig.web;

import com.rateguard.ratelimitconfig.service.PolicyService;
import jakarta.validation.Valid;
import java.net.URI;
import java.security.Principal;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN only (enforced by the shared security chain for /admin/**). Changes take effect without any restart. */
@RestController
@RequestMapping("/admin/rate-limits")
public class AdminRateLimitController {

    private final PolicyService service;

    public AdminRateLimitController(PolicyService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<PolicyResponse> create(@Valid @RequestBody PolicyRequest request, Principal admin) {
        PolicyResponse created = service.create(request, admin.getName());
        return ResponseEntity.created(URI.create("/admin/rate-limits/" + created.id())).body(created);
    }

    @GetMapping
    public List<PolicyResponse> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    public PolicyResponse get(@PathVariable long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    public PolicyResponse update(@PathVariable long id, @Valid @RequestBody PolicyRequest request, Principal admin) {
        return service.update(id, request, admin.getName());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Principal admin) {
        service.delete(id, admin.getName());
        return ResponseEntity.noContent().build();
    }
}
