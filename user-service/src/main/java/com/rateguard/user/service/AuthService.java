package com.rateguard.user.service;

import com.rateguard.user.domain.Plan;
import com.rateguard.user.domain.Role;
import com.rateguard.user.domain.User;
import com.rateguard.user.domain.UserRepository;
import com.rateguard.user.dto.LoginRequest;
import com.rateguard.user.dto.RegisterRequest;
import com.rateguard.user.dto.TokenResponse;
import java.time.Clock;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final Clock clock;
    private final String defaultTenant;
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder encoder, JwtService jwt, Clock clock,
                       @Value("${rateguard.default-tenant:default}") String defaultTenant) {
        this.users = users;
        this.encoder = encoder;
        this.jwt = jwt;
        this.clock = clock;
        this.defaultTenant = defaultTenant;
        // Used to spend comparable time when the email is unknown (reduces user-enumeration via timing).
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    @Transactional
    public User register(RegisterRequest req) {
        String email = req.email().trim().toLowerCase(Locale.ROOT);
        if (users.findByEmailIgnoreCase(email).isPresent()) {
            throw new EmailAlreadyUsedException();
        }
        try {
            return users.saveAndFlush(new User(defaultTenant, email, encoder.encode(req.password()),
                    Role.USER, Plan.BASIC, clock.instant()));
        } catch (DataIntegrityViolationException race) {
            throw new EmailAlreadyUsedException();
        }
    }

    @Transactional(readOnly = true)
    public TokenResponse login(LoginRequest req) {
        var found = users.findByEmailIgnoreCase(req.email().trim());
        String hash = found.map(User::getPasswordHash).orElse(dummyHash);
        boolean matches = encoder.matches(req.password(), hash);
        if (found.isEmpty() || !matches) {
            throw new InvalidCredentialsException();
        }
        return jwt.issue(found.get());
    }

    @Transactional
    public User changePlan(java.util.UUID userId, Plan plan) {
        User user = users.findById(userId).orElseThrow(UserNotFoundException::new);
        user.changePlan(plan, clock.instant());
        return user;
    }

    public static class EmailAlreadyUsedException extends RuntimeException { }
    public static class InvalidCredentialsException extends RuntimeException { }
    public static class UserNotFoundException extends RuntimeException { }
}
