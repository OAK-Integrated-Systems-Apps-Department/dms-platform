package com.oak.dms.tenant.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Adds one more administrator to an organisation that already exists. Same field rules as the administrators
 * created with the organisation ({@link ProvisionTenantRequest.AdditionalAdmin}).
 */
public record CreateTenantAdminRequest(
        @NotBlank
        @Email
        @Size(max = 320)
        String email,
        @NotBlank
        @Size(min = 3, max = 100)
        @Pattern(regexp = "^[a-zA-Z0-9._-]+$",
                message = "username may only contain letters, numbers, dots, hyphens, and underscores")
        String username,
        @NotBlank
        @Size(max = 255)
        String firstName,
        @Size(max = 255)
        String lastName
) {
}
