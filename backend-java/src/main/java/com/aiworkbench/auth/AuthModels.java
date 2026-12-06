package com.aiworkbench.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AuthModels {
    private AuthModels() {}
    public record Credentials(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{3,40}") String username,
            @NotBlank @Size(min = 12, max = 72) String password) {}
    public record Registration(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{3,40}") String username,
            @NotBlank @Size(min = 12, max = 72) String password,
            @NotBlank @Size(max = 80) String displayName) {}
    public record PasswordChange(@NotBlank String currentPassword,
                                 @NotBlank @Size(min = 12, max = 72) String newPassword) {}
    public record UserStatus(@NotBlank @Pattern(regexp = "ACTIVE|DISABLED") String status) {}
    public record AdminCreate(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{3,40}") String username,
            @NotBlank @Size(min = 12, max = 72) String password,
            @NotBlank @Size(max = 80) String displayName,
            @NotBlank @Pattern(regexp = "ADMIN|USER") String role) {}
}
