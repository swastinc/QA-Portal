// src/main/java/com/nathcorp/QAPortal/dto/ChatRequest.java
package com.nathcorp.QAPortal.dto;

public class ChatRequest {
    private String message;
    private String sessionId;
    private String role;

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }

}
