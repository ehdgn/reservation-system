package com.reservation.global.config;

import com.reservation.global.security.SecurityErrorHandler;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;

// 인증(로그인 여부)과 인가(역할 권한)는 여기서, 리소스 소유자 확인(내 가게인가)은 서비스에서 한다 (CLAUDE.md 보안 원칙)
@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

    // 화면이 불러올 수 있는 곳을 우리 서버와 지금 쓰는 주소로만 정한다. 누가 글에 스크립트를 끼워 넣어도 브라우저가 실행하지 않는다.
    // 화면에 외부 파일을 더하면(fragments.html) 여기에도 더해야 한다. data:는 Bootstrap과 app.css가 아이콘을 CSS 안에 넣는 방식
    private static final String CONTENT_SECURITY_POLICY = String.join("; ",
            "default-src 'self'",
            "style-src 'self' https://cdn.jsdelivr.net/npm/bootstrap@5.3.8/ https://fonts.googleapis.com",
            "font-src https://fonts.gstatic.com",
            "img-src 'self' data:",
            "object-src 'none'",
            "base-uri 'none'",
            "form-action 'self'",
            "frame-ancestors 'none'");

    private final SecurityErrorHandler securityErrorHandler;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // 세션 쿠키 로그인은 CSRF 공격 대상이라 끄지 않는다. 토큰은 XSRF-TOKEN 쿠키로 받고 X-XSRF-TOKEN 헤더로 보낸다
                .csrf(csrf -> csrf.spa())
                .authorizeHttpRequests(auth -> auth
                        // 알림 연결(SSE)이 끝날 때 서버 안에서 한 번 더 도는 처리. 처음 요청에서 이미 권한을 확인했다
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        // 지표는 밖으로 열지 않은 포트(9091)에만 있다. 손님이 쓰는 포트에서는 404
                        .requestMatchers("/health", "/prometheus").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/members", "/api/v1/sessions",
                                "/api/v1/password-resets", "/api/v1/password-resets/completion").permitAll()
                        // 운영자는 환불을 처리한 기록에 이름이 남아야 해서 스스로 탈퇴하지 못한다
                        .requestMatchers(HttpMethod.POST, "/api/v1/members/me/withdrawal").hasAnyRole("CUSTOMER", "OWNER")
                        // 규칙은 위에서부터 적용된다. 아래 "가게 조회는 누구나"보다 먼저 막아야 손님 이름·전화번호가 담긴 예약 현황이 공개되지 않는다
                        .requestMatchers(HttpMethod.GET, "/api/v1/stores/*/reservations").hasRole("OWNER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/stores", "/api/v1/stores/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/stores", "/api/v1/stores/*/slots", "/api/v1/demo/store").hasRole("OWNER")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/stores/*", "/api/v1/stores/*/slots/*").hasRole("OWNER")
                        .requestMatchers("/api/v1/stores/*/holidays/*", "/api/v1/stores/*/logo").hasRole("OWNER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/reservations", "/api/v1/stores/*/queue-tickets").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/reservations/*/payment").hasRole("CUSTOMER")
                        // 카카오페이에서 돌아오는 주소와 결과 화면. 로그인을 요구하지 않는 이유는 PaymentController 주석에
                        .requestMatchers(HttpMethod.GET, "/payments/**").permitAll()
                        // 화면. 로그인이 필요한 화면을 그냥 열면 SecurityErrorHandler가 로그인 화면으로 보낸다
                        .requestMatchers(HttpMethod.GET, "/", "/login", "/signup", "/password-reset", "/stores", "/stores/*",
                                "/css/**", "/js/**", "/favicon.svg").permitAll()
                        .requestMatchers("/reservations", "/notices", "/api/v1/notices", "/api/v1/notices/**", "/api/v1/slots/*/vacancy-watch").hasRole("CUSTOMER")
                        .requestMatchers("/owner", "/owner/**").hasRole("OWNER")
                        .requestMatchers("/admin/**", "/api/v1/admin/**").hasRole("ADMIN")
                        // 오류 화면을 그리는 내부 이동. 막으면 오류 화면 대신 로그인 화면이 뜬다
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().authenticated())
                // 로그인 뒤 돌아갈 주소는 ?next=로 넘긴다. 기본 방식은 로그인 안 한 방문마다 Redis에 세션을 만든다
                .requestCache(cache -> cache.disable())
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY)))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(securityErrorHandler)
                        .accessDeniedHandler(securityErrorHandler));
        return http.build();
    }

    // 기본은 BCrypt. 저장값에 {bcrypt} 접두어가 붙어 나중에 알고리즘을 바꿔도 기존 비밀번호를 그대로 확인할 수 있다
    @Bean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    // 직접 만든 로그인 API에서는 Spring Security가 세션 저장을 대신해주지 않아 명시적으로 저장한다.
    // HttpSession은 Spring Session이 Redis로 바꿔치기하므로 결국 Redis에 저장된다
    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }
}
