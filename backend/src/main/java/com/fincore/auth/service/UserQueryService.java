package com.fincore.auth.service;

import com.fincore.auth.repository.UserRepository;
import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cổng đọc thông tin user cho các module khác (không cho inject UserRepository trực tiếp). */
@Service
@RequiredArgsConstructor
public class UserQueryService {

    private final UserRepository userRepository;

    @Transactional(readOnly = true)
    public String getFullName(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.WALLET_NOT_FOUND))
                .getFullName();
    }

    @Transactional(readOnly = true)
    public String getEmail(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED))
                .getEmail();
    }
}
