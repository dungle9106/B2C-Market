package com.marketplace.backend.controller;

import com.marketplace.backend.service.ReferralService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** "Mời bạn bè nhận Xu": the buyer's code and invited friends; the public check of a code on the sign-up page. */
@RestController
@RequiredArgsConstructor
public class ReferralController {

    private final ReferralService referralService;

    @GetMapping("/api/buyer/referrals")
    public ResponseEntity<Map<String, Object>> mine() {
        return ResponseEntity.ok(referralService.mine());
    }

    // under /api/auth: public, like the rest of the sign-up flow
    @GetMapping("/api/auth/referral/{code}")
    public ResponseEntity<Map<String, Object>> lookup(@PathVariable String code) {
        return ResponseEntity.ok(referralService.lookup(code));
    }
}
