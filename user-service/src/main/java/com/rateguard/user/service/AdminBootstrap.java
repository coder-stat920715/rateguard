package com.rateguard.user.service;

import com.rateguard.user.domain.Plan;
import com.rateguard.user.domain.Role;
import com.rateguard.user.domain.User;
import com.rateguard.user.domain.UserRepository;
import java.time.Clock;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/** Creates the first ADMIN from environment variables if (and only if) it does not exist yet. */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final String email;
    private final String password;
    private final String tenant;

    public AdminBootstrap(UserRepository users, PasswordEncoder encoder, Clock clock,
                          @Value("${rateguard.bootstrap.admin-email:}") String email,
                          @Value("${rateguard.bootstrap.admin-password:}") String password,
                          @Value("${rateguard.default-tenant:default}") String tenant) {
        this.users = users;
        this.encoder = encoder;
        this.clock = clock;
        this.email = email;
        this.password = password;
        this.tenant = tenant;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isBlank() || password.isBlank()) {
            log.info("No bootstrap admin configured");
            return;
        }
        if (password.length() < 12) {
            throw new IllegalStateException("RATEGUARD_ADMIN_PASSWORD must be at least 12 characters");
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (users.findByEmailIgnoreCase(normalized).isEmpty()) {
            users.save(new User(tenant, normalized, encoder.encode(password), Role.ADMIN, Plan.ENTERPRISE, clock.instant()));
            log.info("Bootstrap admin created");
        }
    }
}
