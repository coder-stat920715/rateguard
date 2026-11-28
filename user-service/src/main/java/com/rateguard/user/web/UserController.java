package com.rateguard.user.web;

import com.rateguard.user.domain.UserRepository;
import com.rateguard.user.dto.ChangePlanRequest;
import com.rateguard.user.dto.UserResponse;
import com.rateguard.user.service.AuthService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {

    private final UserRepository users;
    private final AuthService auth;

    public UserController(UserRepository users, AuthService auth) {
        this.users = users;
        this.auth = auth;
    }

    @GetMapping("/users/me")
    public ResponseEntity<UserResponse> me(@AuthenticationPrincipal Jwt jwt) {
        return users.findById(UUID.fromString(jwt.getSubject()))
                .map(u -> ResponseEntity.ok(UserResponse.from(u)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PutMapping("/admin/users/{id}/plan")
    public UserResponse changePlan(@PathVariable UUID id, @Valid @RequestBody ChangePlanRequest req) {
        return UserResponse.from(auth.changePlan(id, req.plan()));
    }
}
