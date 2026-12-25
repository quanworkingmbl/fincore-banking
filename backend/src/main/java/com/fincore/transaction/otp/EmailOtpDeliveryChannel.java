package com.fincore.transaction.otp;

import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class EmailOtpDeliveryChannel implements OtpDeliveryChannel {

    private final JavaMailSender mailSender;
    private final OtpProperties otpProperties;

    @Override
    public void sendOtp(String recipientEmail, String challengeId, String otpCode,
                        long expiresInSeconds, String toAccountNumber, BigDecimal amount) {
        if (!otpProperties.mailEnabled()) {
            return;
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(otpProperties.fromEmail());
        message.setTo(recipientEmail);
        message.setSubject("FinCore - Mã OTP xác nhận chuyển tiền");
        message.setText(String.format(
                "Mã OTP xác nhận giao dịch chuyển tiền của bạn là: %s%n"
                        + "Người nhận: %s%n"
                        + "Số tiền: %s VND%n"
                        + "Mã challenge: %s%n"
                        + "Mã có hiệu lực trong %d giây. Không chia sẻ mã này với bất kỳ ai.",
                otpCode, toAccountNumber, amount.toPlainString(), challengeId, expiresInSeconds));
        try {
            mailSender.send(message);
        } catch (MailException ex) {
            log.warn("Không thể gửi email OTP cho challengeId={}: {}", challengeId, ex.getMessage());
        }
    }
}
