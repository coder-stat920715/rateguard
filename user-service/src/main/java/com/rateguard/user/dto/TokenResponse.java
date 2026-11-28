package com.rateguard.user.dto;

public record TokenResponse(String accessToken, String tokenType, long expiresInSeconds) {
}
