package com.bharat.streamly.service;

import com.bharat.streamly.document.UserDocument;
import com.bharat.streamly.dto.TokenResponse;
import com.bharat.streamly.entity.RefreshToken;
import com.bharat.streamly.entity.User;
import com.bharat.streamly.exception.EmailAlreadyExistsException;
import com.bharat.streamly.exception.InvalidCredentialsException;
import com.bharat.streamly.exception.InvalidRefreshTokenException;
import com.bharat.streamly.exception.UsernameAlreadyExistsException;
import com.bharat.streamly.repository.RefreshTokenRepository;
import com.bharat.streamly.repository.UserRepository;
import com.bharat.streamly.repository.UserSearchRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private UserSearchRepository userSearchRepository;

    @InjectMocks
    private AuthService authService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(authService, "refreshExpiration", 604_800_000L);
        lenient().when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private static User user(Long id, String email, String hash) {
        User user = new User();
        user.setId(id);
        user.setEmail(email);
        user.setUsername("bharat");
        user.setPasswordHash(hash);
        return user;
    }

    private static RefreshToken token(String value, boolean revoked, LocalDateTime expiresAt) {
        RefreshToken rt = new RefreshToken();
        rt.setUserId(1L);
        rt.setToken(value);
        rt.setRevoked(revoked);
        rt.setExpiresAt(expiresAt);
        return rt;
    }

    // ---------- signup ----------

    @Test
    void signup_hashesPassword_andIndexesUserForSearch() {
        when(passwordEncoder.encode("secret123")).thenReturn("$2a$10$hashed");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(1L);
            return u;
        });

        User saved = authService.signup("a@b.com", "bharat", "secret123");

        assertThat(saved.getPasswordHash()).isEqualTo("$2a$10$hashed").isNotEqualTo("secret123");
        verify(userSearchRepository).save(any(UserDocument.class));
    }

    @Test
    void signup_takenUsername_givesUsernameError() {
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenThrow(new DataIntegrityViolationException("duplicate"));
        when(userRepository.existsByUsername("bharat")).thenReturn(true);

        assertThatThrownBy(() -> authService.signup("new@b.com", "bharat", "secret123"))
                .isInstanceOf(UsernameAlreadyExistsException.class);
        verify(userSearchRepository, never()).save(any());
    }

    @Test
    void signup_takenEmail_givesEmailError() {
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenThrow(new DataIntegrityViolationException("duplicate"));
        when(userRepository.existsByUsername("newname")).thenReturn(false);

        assertThatThrownBy(() -> authService.signup("a@b.com", "newname", "secret123"))
                .isInstanceOf(EmailAlreadyExistsException.class);
    }

    // ---------- login ----------

    @Test
    void login_correctPassword_returnsBothTokens() {
        when(userRepository.findByEmail("a@b.com")).thenReturn(Optional.of(user(1L, "a@b.com", "hash")));
        when(passwordEncoder.matches("secret123", "hash")).thenReturn(true);
        when(jwtService.generateToken(1L)).thenReturn("access-jwt");

        TokenResponse tokens = authService.login("a@b.com", "secret123");

        assertThat(tokens.accessToken()).isEqualTo("access-jwt");
        assertThat(tokens.refreshToken()).isNotBlank();
    }

    @Test
    void login_wrongPassword_isRejected() {
        when(userRepository.findByEmail("a@b.com")).thenReturn(Optional.of(user(1L, "a@b.com", "hash")));
        when(passwordEncoder.matches("wrong", "hash")).thenReturn(false);

        assertThatThrownBy(() -> authService.login("a@b.com", "wrong"))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(jwtService, never()).generateToken(any());
    }

    // ---------- refresh ----------

    @Test
    void refresh_rotatesToken() {
        RefreshToken old = token("old", false, LocalDateTime.now().plusDays(1));
        when(refreshTokenRepository.findByToken("old")).thenReturn(Optional.of(old));
        when(jwtService.generateToken(1L)).thenReturn("new-access");

        TokenResponse tokens = authService.refresh("old");

        assertThat(old.isRevoked()).isTrue();
        assertThat(tokens.refreshToken()).isNotEqualTo("old");
    }

    @Test
    void refresh_reusedToken_logsOutEverySession() {
        RefreshToken reused = token("used", true, LocalDateTime.now().plusDays(1));
        RefreshToken s1 = token("s1", false, LocalDateTime.now().plusDays(1));
        RefreshToken s2 = token("s2", false, LocalDateTime.now().plusDays(1));
        when(refreshTokenRepository.findByToken("used")).thenReturn(Optional.of(reused));
        when(refreshTokenRepository.findAllByUserId(1L)).thenReturn(List.of(s1, s2));

        assertThatThrownBy(() -> authService.refresh("used"))
                .isInstanceOf(InvalidRefreshTokenException.class);
        assertThat(s1.isRevoked()).isTrue();
        assertThat(s2.isRevoked()).isTrue();
        verify(jwtService, never()).generateToken(any());
    }

    @Test
    void refresh_expiredToken_isDeleted() {
        RefreshToken expired = token("exp", false, LocalDateTime.now().minusMinutes(1));
        when(refreshTokenRepository.findByToken("exp")).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> authService.refresh("exp")).isInstanceOf(InvalidRefreshTokenException.class);
        verify(refreshTokenRepository).delete(expired);
    }
}
