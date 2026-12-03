package com.opervia.example.serviceCompliance.features.iam.data.remote

data class ActivateInvitationRequest(val token: String, val password: String)

// Request DTOs
data class LoginRequestDto(
    val identifier: String,
    val password: String
)

// Response DTOs
data class LoginResponseDto(
    val token: String,
    val userId: Long,
    val fullName: String,
    val email: String,
    val documentNumber: String?,
    val role: String,
    val refreshToken: String
)

// Refresh DTO
data class RefreshRequestDto(
    val refreshToken: String
)

data class CurrentUserResponse(
    val id: Long,
    val fullName: String,
    val email: String,
    val documentNumber: String?,
    val role: String
)
