package com.fincore.auth.security;

import java.util.UUID;

public record AuthUser(UUID userId, String role) {
}
