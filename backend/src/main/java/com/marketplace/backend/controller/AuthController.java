package com.marketplace.backend.controller;

import com.marketplace.backend.dto.request.LoginRequest;
import com.marketplace.backend.dto.request.RegisterRequest;
import com.marketplace.backend.dto.response.AuthResponse;
import com.marketplace.backend.security.CurrentUser;
import com.marketplace.backend.service.AccountSecurityService;
import com.marketplace.backend.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

// Email/password auth lives here. "Tiep tuc voi Google / Facebook / GitHub" does NOT go through
// this controller: the browser is sent to /oauth2/authorization/{provider} and
// Spring Security's oauth2Login() handles it (see SecurityConfig, SocialLoginSettings and
// OAuth2LoginSuccessHandler); this controller only lists the providers that are set up.
// /api/account/** is the signed-in user's own security page (every role).
@RestController
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final AccountSecurityService security;
    private final com.marketplace.backend.service.EmailAccountService emailAccount;
    private final com.marketplace.backend.security.SocialLoginSettings socialLogin;
    private final com.marketplace.backend.service.CaptchaService captcha;

    // { providers: [{ id, name }], startBase } - the social sign-in buttons to show
    @GetMapping("/api/auth/oauth2/providers")
    public ResponseEntity<Map<String, Object>> socialProviders() {
        return ResponseEntity.ok(socialLogin.publicInfo());
    }

    // slider puzzle before sign-up: { enabled, id, image, piece, pieceY, width, height, pieceSize }
    @GetMapping("/api/auth/captcha")
    public ResponseEntity<Map<String, Object>> captcha() {
        if (!captcha.enabled()) return ResponseEntity.ok(Map.of("enabled", false));
        Map<String, Object> c = new java.util.LinkedHashMap<>(captcha.create(com.marketplace.backend.security.RequestInfo.current().ip()));
        c.put("enabled", true);
        return ResponseEntity.ok(c);
    }

    // { id, x, durationMs, trail: [x...] } -> { ok, token? | message }
    @PostMapping("/api/auth/captcha/verify")
    public ResponseEntity<Map<String, Object>> verifyCaptcha(@RequestBody Map<String, Object> body) {
        Object x = body.get("x"), d = body.get("durationMs"), t = body.get("trail");
        @SuppressWarnings("unchecked")
        java.util.List<Number> trail = t instanceof java.util.List<?> l ? (java.util.List<Number>) l : null;
        return ResponseEntity.ok(captcha.verify((String) body.get("id"), x instanceof Number n ? n.doubleValue() : null,
                d instanceof Number n ? n.longValue() : null, trail));
    }

    @PostMapping("/api/auth/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.ok(authService.register(request));
    }

    // a session, or { twoFactorRequired, challenge } when the account uses two-step verification
    @PostMapping("/api/auth/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    // body: { challenge, code } - the authenticator code or a backup code
    @PostMapping("/api/auth/login/2fa")
    public ResponseEntity<AuthResponse> loginTwoFactor(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(authService.loginTwoFactor(body.get("challenge"), body.get("code")));
    }

    // body: { refreshToken } -> new access token + new refresh token
    @PostMapping("/api/auth/refresh")
    public ResponseEntity<AuthResponse> refresh(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(authService.refresh(body.get("refreshToken")));
    }

    // body: { refreshToken } -> a separate session for another browser tab (the given token is not rotated)
    @PostMapping("/api/auth/session/fork")
    public ResponseEntity<AuthResponse> fork(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(authService.fork(body.get("refreshToken")));
    }

    // ends this tab's session; body { refreshToken } (optional) also ends that session, e.g. the seed for new tabs
    @PostMapping("/api/auth/logout")
    public ResponseEntity<Void> logout(@RequestHeader(value = "Authorization", required = false) String authHeader,
                                       @RequestBody(required = false) Map<String, String> body) {
        authService.logout(authHeader != null && authHeader.startsWith("Bearer ") ? authHeader.substring(7) : null);
        if (body != null) authService.logoutRefresh(body.get("refreshToken"));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/auth/me")
    public ResponseEntity<AuthResponse> me(@RequestHeader("Authorization") String authHeader) {
        return ResponseEntity.ok(authService.me(CurrentUser.id(), authHeader.substring(7)));
    }

    // ==================== e-mail links ====================

    // body: { token } - the link of the verification e-mail
    @PostMapping("/api/auth/verify-email")
    public ResponseEntity<Map<String, Object>> verifyEmail(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(emailAccount.verify(body.get("token")));
    }

    // body: { email, captchaToken } - always 204, whether or not the e-mail has an account.
    // The slider puzzle comes first: each request sends an e-mail, a bot must not flood someone's inbox
    @PostMapping("/api/auth/forgot-password")
    public ResponseEntity<Void> forgotPassword(@RequestBody Map<String, String> body) {
        captcha.consume(body.get("captchaToken"));
        emailAccount.forgotPassword(body.get("email"));
        return ResponseEntity.noContent().build();
    }

    // body: { email, code } -> { resetToken } (valid 10 minutes, for /api/auth/reset-password)
    @PostMapping("/api/auth/reset-password/verify-code")
    public ResponseEntity<Map<String, Object>> verifyResetCode(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(emailAccount.verifyResetCode(body.get("email"), body.get("code")));
    }

    // body: { token, newPassword }
    @PostMapping("/api/auth/reset-password")
    public ResponseEntity<Void> resetPassword(@RequestBody Map<String, String> body) {
        emailAccount.resetPassword(body.get("token"), body.get("newPassword"));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/account/verify-email/send")
    public ResponseEntity<Map<String, Object>> sendVerification() {
        return ResponseEntity.ok(emailAccount.sendVerification());
    }

    // ==================== account security ====================

    @GetMapping("/api/account/security")
    public ResponseEntity<Map<String, Object>> security() {
        return ResponseEntity.ok(security.overview());
    }

    // body: { currentPassword, newPassword }
    @PostMapping("/api/account/password")
    public ResponseEntity<Map<String, Object>> changePassword(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(security.changePassword(body.get("currentPassword"), body.get("newPassword")));
    }

    // ==================== linked Google / Facebook / GitHub accounts ====================

    // -> { token, startBase }: open /oauth2/authorization/{provider}?link=<token>
    @PostMapping("/api/account/oauth/link-token")
    public ResponseEntity<Map<String, Object>> linkToken() {
        return ResponseEntity.ok(security.linkToken());
    }

    @DeleteMapping("/api/account/oauth/{provider}")
    public ResponseEntity<Map<String, Object>> unlink(@PathVariable String provider) {
        return ResponseEntity.ok(security.unlink(provider));
    }

    @PostMapping("/api/account/2fa/setup")
    public ResponseEntity<Map<String, Object>> setupTwoFactor() {
        return ResponseEntity.ok(security.setupTwoFactor());
    }

    // body: { code }
    @PostMapping("/api/account/2fa/enable")
    public ResponseEntity<Map<String, Object>> enableTwoFactor(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(security.enableTwoFactor(body.get("code")));
    }

    // body: { password, code }
    @PostMapping("/api/account/2fa/disable")
    public ResponseEntity<Void> disableTwoFactor(@RequestBody Map<String, String> body) {
        security.disableTwoFactor(body.get("password"), body.get("code"));
        return ResponseEntity.noContent().build();
    }

    // body: { code }
    @PostMapping("/api/account/2fa/backup-codes")
    public ResponseEntity<Map<String, Object>> backupCodes(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(security.regenerateBackupCodes(body.get("code")));
    }

    @DeleteMapping("/api/account/sessions/{id}")
    public ResponseEntity<Void> revokeSession(@PathVariable String id) {
        security.revokeSession(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/account/sessions/revoke-others")
    public ResponseEntity<Map<String, Object>> revokeOthers() {
        return ResponseEntity.ok(security.revokeOtherSessions());
    }
}
