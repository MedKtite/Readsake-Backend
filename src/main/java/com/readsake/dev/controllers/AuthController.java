package com.readsake.dev.controllers;

import com.readsake.dev.dto.auth.ForgotPasswordRequest;
import com.readsake.dev.dto.auth.LoginRequest;
import com.readsake.dev.dto.auth.OAuthLoginRequest;
import com.readsake.dev.dto.auth.RegisterRequest;
import com.readsake.dev.dto.auth.ResetPasswordRequest;
import com.readsake.dev.dto.auth.UserResponse;
import com.readsake.dev.dto.auth.VerifyEmailRequest;
import com.readsake.dev.entities.User;
import com.readsake.dev.exceptions.UnauthorizedException;
import com.readsake.dev.security.CustomUserDetails;
import com.readsake.dev.services.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth")
public class AuthController {

    @Autowired
    private AuthService authService;

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest req,
                                                 HttpServletResponse response) {
        User u = authService.register(req, response);
        return ResponseEntity.status(HttpStatus.CREATED).body(UserResponse.from(u));
    }

    @PostMapping("/login")
    public ResponseEntity<UserResponse> login(@Valid @RequestBody LoginRequest req,
                                              HttpServletResponse response) {
        User u = authService.login(req, response);
        return ResponseEntity.ok(UserResponse.from(u));
    }

    @PostMapping("/oauth/google")
    public ResponseEntity<UserResponse> loginGoogle(@Valid @RequestBody OAuthLoginRequest req,
                                                    HttpServletResponse response) {
        User u = authService.loginWithGoogle(req, response);
        return ResponseEntity.ok(UserResponse.from(u));
    }

    @PostMapping("/oauth/apple")
    public ResponseEntity<UserResponse> loginApple(@Valid @RequestBody OAuthLoginRequest req,
                                                   HttpServletResponse response) {
        User u = authService.loginWithApple(req, response);
        return ResponseEntity.ok(UserResponse.from(u));
    }

    @PostMapping("/oauth/x")
    public ResponseEntity<UserResponse> loginX(@Valid @RequestBody OAuthLoginRequest req,
                                               HttpServletResponse response) {
        User u = authService.loginWithX(req, response);
        return ResponseEntity.ok(UserResponse.from(u));
    }

    @PostMapping("/refresh")
    public ResponseEntity<UserResponse> refresh(HttpServletRequest request,
                                                HttpServletResponse response) {
        User u = authService.refresh(request, response);
        return ResponseEntity.ok(UserResponse.from(u));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletResponse response) {
        authService.logout(response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/password/forgot")
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest req) {
        authService.requestPasswordReset(req);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/password/reset")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest req) {
        authService.resetPassword(req);
        return ResponseEntity.noContent().build();
    }

    /** Confirms the signed-in user's email with the 6-digit code they were sent. */
    @PostMapping("/verify-email")
    public ResponseEntity<Void> verifyEmail(@AuthenticationPrincipal CustomUserDetails me,
                                            @Valid @RequestBody VerifyEmailRequest req) {
        if (me == null) {
            throw new UnauthorizedException("Sign in to verify your email.");
        }
        authService.verifyEmail(me.getUserId(), req.getCode());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/resend-verification")
    public ResponseEntity<Void> resendVerification(
            @AuthenticationPrincipal CustomUserDetails me) {
        if (me != null) {
            authService.resendVerificationEmail(me.getUserId());
        }
        return ResponseEntity.noContent().build();
    }
}
