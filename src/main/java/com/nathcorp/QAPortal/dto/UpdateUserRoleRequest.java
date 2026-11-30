package com.nathcorp.QAPortal.dto;

public class UpdateUserRoleRequest {

    @jakarta.validation.constraints.NotBlank
    @jakarta.validation.constraints.Email
    @jakarta.validation.constraints.Size(max = 254)
    private String email;
    @jakarta.validation.constraints.NotBlank
    @jakarta.validation.constraints.Pattern(regexp = "ADMIN|QAMANAGER|QAENGINEER|DEVMANAGER|DEVENGINEER|DEFAULTUSER")
    private String role;

    public UpdateUserRoleRequest() {}

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }
}
