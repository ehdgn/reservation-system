package com.reservation.global.security;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import com.reservation.global.error.ErrorCode;
import com.reservation.global.error.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

// 401·403은 컨트롤러에 도달하기 전에 보안 필터에서 나가므로 GlobalExceptionHandler를 거치지 않는다.
// 여기서 같은 에러 형식({ "error": {...} })으로 응답한다 (1주차 점검에서 남겨둔 할 일)
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final JsonMapper jsonMapper;

    // 로그인하지 않음 → 401
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e) throws IOException {
        if (isPage(request)) {
            String query = request.getQueryString() == null ? "" : "?" + request.getQueryString();
            response.sendRedirect("/login?next=" + URLEncoder.encode(request.getRequestURI() + query, StandardCharsets.UTF_8));
            return;
        }
        write(response, ErrorCode.UNAUTHORIZED, null);
    }

    // 로그인은 했지만 권한 없음, 또는 CSRF 토큰 없음 → 403
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e) throws IOException {
        String details = e instanceof CsrfException ? "CSRF 토큰이 없거나 올바르지 않습니다." : null;
        log.warn("접근 거부: {} {} ({})", request.getMethod(), request.getRequestURI(), e.getClass().getSimpleName());
        if (isPage(request)) {
            response.sendError(ErrorCode.FORBIDDEN.getStatus().value()); // templates/error.html
            return;
        }
        write(response, ErrorCode.FORBIDDEN, details);
    }

    // 주소창으로 여는 화면. API는 화면의 JS나 k6가 부르므로 계속 JSON으로 답한다
    private boolean isPage(HttpServletRequest request) {
        return HttpMethod.GET.matches(request.getMethod()) && !request.getRequestURI().startsWith("/api/");
    }

    private void write(HttpServletResponse response, ErrorCode code, String details) throws IOException {
        response.setStatus(code.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        jsonMapper.writeValue(response.getWriter(), ErrorResponse.of(code, details));
    }
}
