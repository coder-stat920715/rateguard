package com.rateguard.ratelimitconfig.web;

import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.ratelimitconfig.service.PolicyService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service (shared secret, never routed by the gateway). 204 when the caller is already up to date. */
@RestController
@RequestMapping("/internal/policies")
public class InternalPolicyController {

    private final PolicyService service;

    public InternalPolicyController(PolicyService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<PolicySnapshotDto> policies(@RequestParam(defaultValue = "-1") long sinceVersion) {
        PolicySnapshotDto snapshot = service.snapshot();
        return snapshot.version() == sinceVersion ? ResponseEntity.noContent().build() : ResponseEntity.ok(snapshot);
    }
}
