package com.fincore.transaction.dto;

public record OtpChallengeResponse(String challengeId, long expiresIn) {
}
