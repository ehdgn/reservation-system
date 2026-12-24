package com.reservation.view;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.ModelAndView;

// 화면 요청에서 난 오류는 JSON이 아니라 오류 화면으로 보여준다. GlobalExceptionHandler(JSON)보다 먼저 적용된다
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@ControllerAdvice(assignableTypes = PageController.class)
public class PageExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ModelAndView handleBusiness(BusinessException e) {
        log.warn("업무 오류: {}", e.getMessage());
        return errorPage(e.getErrorCode());
    }

    // 주소의 날짜나 번호가 잘못되었거나(?date=abc) 글자가 깨진 경우(?q=%zz)
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, InvalidParameterException.class})
    public ModelAndView handleBadAddress(Exception e) {
        log.warn("잘못된 요청: {}", e.getMessage());
        return errorPage(ErrorCode.INVALID_INPUT);
    }

    @ExceptionHandler(Exception.class)
    public ModelAndView handleUnexpected(Exception e) {
        log.error("처리하지 못한 예외", e);
        return errorPage(ErrorCode.INTERNAL_ERROR);
    }

    private ModelAndView errorPage(ErrorCode code) {
        ModelAndView page = new ModelAndView("error", code.getStatus());
        page.addObject("status", code.getStatus().value());
        return page;
    }
}
