// src/main/java/com/nathcorp/QAPortal/dto/ChatRequest.java
package com.nathcorp.QAPortal.dto;

import java.util.List;

public class ChatRequest {
    private String message;
    private String sessionId;
    private String role;
    private List<String> fileIds;


    public List<String> getFileIds() {
        return fileIds;
    }

    public void setFileIds(List<String> fileIds) {
        this.fileIds = fileIds;
    }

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
