package com.rateguard.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rateguard.user.domain.Plan;
import com.rateguard.user.domain.Role;
import com.rateguard.user.domain.User;
import com.rateguard.user.domain.UserRepository;
import com.rateguard.user.dto.LoginRequest;
import com.rateguard.user.dto.RegisterRequest;
import com.rateguard.user.dto.TokenResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock UserRepository users;
    @Mock JwtService jwt;
    final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    AuthService service;

    @BeforeEach
    void setUp() {
        service = new AuthService(users, encoder, jwt, Clock.systemUTC(), "default");
    }

    @Test
    void registerAlwaysCreatesBasicUserInDefaultTenant() {
        when(users.findByEmailIgnoreCase("a@b.com")).thenReturn(Optional.empty());
        when(users.saveAndFlush(any(User.class))).thenAnswer(i -> i.getArgument(0));
        User saved = service.register(new RegisterRequest("  A@B.com ", "correct-horse-battery"));
        assertThat(saved.getRole()).isEqualTo(Role.USER);
        assertThat(saved.getPlan()).isEqualTo(Plan.BASIC);
        assertThat(saved.getTenantId()).isEqualTo("default");
        assertThat(saved.getEmail()).isEqualTo("a@b.com");
        assertThat(saved.getPasswordHash()).isNotEqualTo("correct-horse-battery");
    }

    @Test
    void duplicateEmailIsRejected() {
        when(users.findByEmailIgnoreCase("a@b.com")).thenReturn(Optional.of(existing("x")));
        assertThatThrownBy(() -> service.register(new RegisterRequest("a@b.com", "correct-horse-battery")))
                .isInstanceOf(AuthService.EmailAlreadyUsedException.class);
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void loginSucceedsWithCorrectPassword() {
        User u = existing("correct-horse-battery");
        when(users.findByEmailIgnoreCase("a@b.com")).thenReturn(Optional.of(u));
        when(jwt.issue(u)).thenReturn(new TokenResponse("tok", "Bearer", 900));
        assertThat(service.login(new LoginRequest("a@b.com", "correct-horse-battery")).accessToken()).isEqualTo("tok");
    }

    @Test
    void wrongPasswordAndUnknownUserGiveSameError() {
        when(users.findByEmailIgnoreCase("a@b.com")).thenReturn(Optional.of(existing("right-password-1")));
        when(users.findByEmailIgnoreCase("nobody@b.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.login(new LoginRequest("a@b.com", "wrong")))
                .isInstanceOf(AuthService.InvalidCredentialsException.class);
        assertThatThrownBy(() -> service.login(new LoginRequest("nobody@b.com", "wrong")))
                .isInstanceOf(AuthService.InvalidCredentialsException.class);
    }

    private User existing(String rawPassword) {
        return new User("default", "a@b.com", encoder.encode(rawPassword), Role.USER, Plan.BASIC, Instant.now());
    }
}
