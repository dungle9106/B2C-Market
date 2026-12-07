package com.marketplace.backend.controller;

import com.marketplace.backend.dto.response.PageResponse;
import com.marketplace.backend.service.EmailService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

// "Hộp thư Shoppi": every e-mail the platform sent to the logged-in user (any role), delivered by SMTP or not.
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/mailbox")
public class MailboxController {

    private final EmailService email;

    @GetMapping
    public ResponseEntity<PageResponse<Map<String, Object>>> list(@RequestParam(defaultValue = "false") boolean unread,
                                                                  @RequestParam(required = false) String q,
                                                                  @RequestParam(defaultValue = "0") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(email.mailbox(unread, q, page, size));
    }

    @GetMapping("/unread")
    public ResponseEntity<Map<String, Long>> unread() {
        return ResponseEntity.ok(Map.of("count", email.mailboxUnread()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> open(@PathVariable Long id) {
        return ResponseEntity.ok(email.mailboxMessage(id));
    }

    @PostMapping("/read-all")
    public ResponseEntity<Map<String, Integer>> readAll() {
        return ResponseEntity.ok(Map.of("updated", email.mailboxReadAll()));
    }
}
