package com.fincore.transaction.otp;

import java.math.BigDecimal;

public interface OtpDeliveryChannel {
    void sendOtp(String recipientEmail, String challengeId, String otpCode,
                 long expiresInSeconds, String toAccountNumber, BigDecimal amount);
}
