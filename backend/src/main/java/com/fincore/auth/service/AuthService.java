package com.fincore.auth.service;

import com.fincore.auth.dto.LoginRequest;
import com.fincore.auth.dto.RefreshRequest;
import com.fincore.auth.dto.RegisterRequest;
import com.fincore.auth.dto.RegisterResponse;
import com.fincore.auth.dto.TokenResponse;
import com.fincore.auth.entity.RefreshToken;
import com.fincore.auth.entity.User;
import com.fincore.auth.entity.UserStatus;
import com.fincore.auth.repository.RefreshTokenRepository;
import com.fincore.auth.repository.UserRepository;
import com.fincore.auth.security.JwtProperties;
import com.fincore.auth.security.JwtService;
import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.wallet.entity.Wallet;
import com.fincore.wallet.service.WalletService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final WalletService walletService;

    /** User + ledger account + ví được tạo trong cùng một transaction. */
    @Transactional
    public RegisterResponse register(RegisterRequest req) {
        String email = req.email().trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmail(email) || userRepository.existsByPhone(req.phone())) {
            throw new AppException(ErrorCode.USER_ALREADY_EXISTS);
        }
        User user = userRepository.save(new User(email, req.phone(),
                passwordEncoder.encode(req.password()), req.fullName().trim()));
        Wallet wallet = walletService.createWalletForUser(user.getId(), user.getFullName());
        return new RegisterResponse(user.getId(), wallet.getAccountNumber());
    }

    @Transactional
    public TokenResponse login(LoginRequest req) {
        User user = userRepository.findByEmail(req.email().trim().toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_CREDENTIALS));
        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN, "Tài khoản đã bị khóa");
        }
        return issueTokens(user);
    }

    /**
     * Rotate refresh token. Token đã thu hồi mà bị dùng lại => nghi bị đánh cắp, thu hồi toàn bộ token của user.
     * noRollbackFor: việc thu hồi phải được commit dù ném lỗi.
     */
    @Transactional(noRollbackFor = AppException.class)
    public TokenResponse refresh(RefreshRequest req) {
        RefreshToken stored = refreshTokenRepository.findByTokenHash(hash(req.refreshToken()))
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        if (stored.isRevoked()) {
            refreshTokenRepository.revokeAllByUserId(stored.getUserId());
            throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        if (stored.isExpired()) {
            throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        User user = userRepository.findById(stored.getUserId())
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN, "Tài khoản đã bị khóa");
        }
        stored.revoke();
        return issueTokens(user);
    }

    @Transactional
    public void logout(RefreshRequest req) {
        refreshTokenRepository.findByTokenHash(hash(req.refreshToken())).ifPresent(RefreshToken::revoke);
    }

    private TokenResponse issueTokens(User user) {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        refreshTokenRepository.save(new RefreshToken(user.getId(), hash(refreshToken),
                Instant.now().plus(jwtProperties.refreshTtl())));
        String access = jwtService.generateAccessToken(user.getId(), user.getRole().name());
        return new TokenResponse(access, refreshToken, jwtService.accessTtlSeconds());
    }

    private static String hash(String token) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
