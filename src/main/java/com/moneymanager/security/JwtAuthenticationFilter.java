package com.moneymanager.security;

import com.moneymanager.common.dto.ApiErrorResponse;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final JwtService jwt;
    private final UserRepository users;
    private final ObjectMapper objectMapper;
    private final boolean otpEnabled;

    public JwtAuthenticationFilter(JwtService jwt, UserRepository users, ObjectMapper objectMapper,
                                   @Value("${app.otp.enabled:false}") boolean otpEnabled) {
        this.jwt = jwt;
        this.users = users;
        this.objectMapper = objectMapper;
        this.otpEnabled = otpEnabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null) {
            try {
                if (!header.startsWith("Bearer ") || header.length() > 4096) {
                    throw new IllegalArgumentException("Invalid bearer token");
                }
                JwtService.AccessClaims claims = jwt.parseAccessToken(header.substring(7));
                Long userId = claims.userId();
                User user = users.findById(userId).orElseThrow(() -> new IllegalArgumentException("Invalid user"));
                if (claims.authenticationVersion() != user.getAuthenticationVersion()
                        || (otpEnabled && !user.isMobileVerified()) || !"ACTIVE".equals(user.getStatus())) {
                    throw new IllegalArgumentException("Invalid user");
                }
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(userId, null, List.of()));
            } catch (JwtException | IllegalArgumentException exception) {
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                objectMapper.writeValue(response.getOutputStream(), ApiErrorResponse.of(
                        "Invalid or expired access token", ErrorCode.INVALID_ACCESS_TOKEN.name(), null));
                return;
            }
        }
        chain.doFilter(request, response);
    }
}