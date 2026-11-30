package com.nathcorp.QAPortal.controller;

import com.nathcorp.QAPortal.Entity.Notification;
import com.nathcorp.QAPortal.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.List;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    @Autowired
    private NotificationService notificationService;

    private void requireOwner(OidcUser principal, String userId) {
        String email = principal == null ? null : principal.getPreferredUsername();
        if ((email == null || email.isBlank()) && principal != null) email = principal.getEmail();
        if (email == null || userId == null || !email.equalsIgnoreCase(userId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Notification access denied.");
    }

    @PostMapping
    public ResponseEntity<Notification> createNotification(
            @RequestBody Notification notification
    ) {

        Notification created =
                notificationService.createNotification(notification);

        return ResponseEntity.ok(created);
    }

    @GetMapping("/user/{userId}")
    public ResponseEntity<List<Notification>> getNotificationsByUserId(
            @PathVariable String userId, @AuthenticationPrincipal OidcUser principal
    ) {
        requireOwner(principal, userId);

        List<Notification> notifications =
                notificationService.getNotificationsByUserId(userId);

        return ResponseEntity.ok(notifications);
    }

    @GetMapping("/user/{userId}/unread")
    public ResponseEntity<List<Notification>> getUnreadNotificationsByUserId(
            @PathVariable String userId, @AuthenticationPrincipal OidcUser principal
    ) {
        requireOwner(principal, userId);

        List<Notification> notifications =
                notificationService.getUnreadNotificationsByUserId(userId);

        return ResponseEntity.ok(notifications);
    }

    @PatchMapping("/{id}/read")
    public ResponseEntity<Notification> markAsRead(
            @PathVariable String id, @AuthenticationPrincipal OidcUser principal
    ) {
        Notification existing = notificationService.getById(id);
        if (existing == null) return ResponseEntity.notFound().build();
        requireOwner(principal, existing.getUserId());

        Notification updated =
                notificationService.markAsRead(id);

        if (updated != null) {
            return ResponseEntity.ok(updated);
        }

        return ResponseEntity.notFound().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteNotification(
            @PathVariable String id, @AuthenticationPrincipal OidcUser principal
    ) {
        Notification existing = notificationService.getById(id);
        if (existing == null) return ResponseEntity.notFound().build();
        requireOwner(principal, existing.getUserId());

        notificationService.deleteNotification(id);

        return ResponseEntity.noContent().build();
    }
}
