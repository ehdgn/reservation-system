package com.reservation.notice;

import java.io.IOException;

import com.reservation.global.security.LoginMember;
import com.reservation.global.web.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// 손님만 (SecurityConfig). 항상 로그인한 본인의 알림만 다루므로 주소에 회원 번호를 받지 않는다
@Slf4j
@RestController
@RequiredArgsConstructor
public class NoticeController {

    private final NoticeService noticeService;
    private final NoticeStream noticeStream;

    @GetMapping("/api/v1/notices")
    public PageResponse<NoticeResponse> list(@AuthenticationPrincipal LoginMember loginMember,
                                             @PageableDefault(size = 20) Pageable pageable) {
        return PageResponse.from(noticeService.list(loginMember.getId(),
                PageResponse.newestFirst(pageable.getPageNumber(), pageable.getPageSize())));
    }

    @PatchMapping("/api/v1/notices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@AuthenticationPrincipal LoginMember loginMember, @Valid @RequestBody ReadNoticesRequest request) {
        noticeService.read(loginMember.getId(), request.readUpTo());
    }

    @GetMapping(value = "/api/v1/notices/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal LoginMember loginMember) {
        return noticeStream.connect(loginMember.getId());
    }

    // 손님이 화면을 닫으면 다음에 보낼 때 여기로 온다. 늘 있는 일이라 공통 처리기의 ERROR 로그로 남기지 않는다
    @ExceptionHandler(IOException.class)
    public void disconnected(IOException e) {
        log.debug("알림 연결이 끊김: {}", e.getMessage());
    }
}
