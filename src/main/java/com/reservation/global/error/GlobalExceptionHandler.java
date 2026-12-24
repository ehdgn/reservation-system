package com.reservation.global.error;

import java.util.Map;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

// Spring MVC 표준 예외(없는 경로 404, 잘못된 메서드 405, 깨진 JSON 400 등)는 부모 클래스가 원래 상태 코드로 처리하고,
// 응답 본문만 공통 에러 형식으로 바꾼다. 이걸 빼면 아래 Exception 핸들러가 전부 500으로 삼킴
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private final MeterRegistry meterRegistry;

    // 정원 초과 같은 예상된 업무 오류는 WARN. 부하 테스트에서 정상 거절마다 ERROR가 쌓이지 않도록 구분
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        log.warn("업무 오류: {}", e.getMessage());
        count(e.getErrorCode());
        return ResponseEntity.status(e.getErrorCode().getStatus())
                .body(ErrorResponse.of(e.getErrorCode(), e.getDetails()));
    }

    // 주소창으로 없는 주소를 연 경우 (Accept: text/html). fetch나 k6는 text/html을 요청하지 않으므로 그대로 JSON을 받는다
    @ExceptionHandler(exception = {NoResourceFoundException.class, BusinessException.class}, produces = MediaType.TEXT_HTML_VALUE)
    public ModelAndView handlePageNotFound(Exception e) {
        log.warn("화면 오류: {}", e.getMessage());
        HttpStatus status = e instanceof BusinessException b ? b.getErrorCode().getStatus() : HttpStatus.NOT_FOUND;
        return new ModelAndView("error", Map.of("status", status.value()), status);
    }

    // 로그인 실패. 이메일이 없는지 비밀번호가 틀렸는지 구분하지 않는다 (가입 여부를 알려주지 않기 위해)
    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleAuthentication(AuthenticationException e) {
        log.warn("로그인 실패: {}", e.getClass().getSimpleName());
        count(ErrorCode.LOGIN_FAILED);
        return ResponseEntity.status(ErrorCode.LOGIN_FAILED.getStatus())
                .body(ErrorResponse.of(ErrorCode.LOGIN_FAILED, null));
    }

    // 주소의 글자가 깨진 경우 (?q=%zz). 보낸 쪽의 잘못이므로 500이 아니라 400
    @ExceptionHandler(InvalidParameterException.class)
    public ResponseEntity<ErrorResponse> handleBrokenParameter(InvalidParameterException e) {
        log.warn("잘못된 요청: {}", e.getMessage());
        return ResponseEntity.badRequest().body(ErrorResponse.of(ErrorCode.INVALID_INPUT, null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e) {
        log.error("처리하지 못한 예외", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of(ErrorCode.INTERNAL_ERROR, null));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String details = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .collect(Collectors.joining(", "));
        log.warn("입력값 검증 실패: {}", details);
        return ResponseEntity.status(status).headers(headers).body(ErrorResponse.of(ErrorCode.INVALID_INPUT, details));
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception e, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (status.is5xxServerError()) {
            log.error("요청 처리 실패", e);
        } else {
            log.warn("잘못된 요청: {}", e.getMessage());
        }
        return ResponseEntity.status(status).headers(headers).body(ErrorResponse.of(toErrorCode(status), e.getMessage()));
    }

    // 마감, 로그인 실패, 횟수 초과가 갑자기 늘어나는 것을 그래프로 본다
    private void count(ErrorCode errorCode) {
        meterRegistry.counter("business.errors", "code", errorCode.name()).increment();
    }

    private ErrorCode toErrorCode(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> ErrorCode.RESOURCE_NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            default -> status.is4xxClientError() ? ErrorCode.INVALID_INPUT : ErrorCode.INTERNAL_ERROR;
        };
    }
}
