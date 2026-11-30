package com.nathcorp.QAPortal.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Safe public errors; never include provider responses or credentials. */
public class AiPolicyException extends ResponseStatusException {
    public AiPolicyException(HttpStatus status, String message) { super(status, message); }
}
