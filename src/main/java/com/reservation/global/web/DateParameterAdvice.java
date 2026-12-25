package com.reservation.global.web;

import java.beans.PropertyEditorSupport;
import java.time.DateTimeException;
import java.time.LocalDate;

import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;

// 주소로 받는 모든 날짜(?date=, /holidays/{date})를 MySQL이 다룰 수 있는 1~9999년으로 제한한다.
// 자바는 -999999999년도 날짜로 받아서, 그대로 두면 계산이나 쿼리에서 500이 난다
@ControllerAdvice
public class DateParameterAdvice {

    @InitBinder
    void limitDates(WebDataBinder binder) {
        binder.registerCustomEditor(LocalDate.class, new PropertyEditorSupport() {
            @Override
            public void setAsText(String text) {
                if (text.isBlank()) { // ?date= 는 날짜를 고르지 않은 것
                    setValue(null);
                    return;
                }
                try {
                    LocalDate date = LocalDate.parse(text);
                    if (date.getYear() < 1 || date.getYear() > 9999) throw new IllegalArgumentException("날짜의 연도는 1~9999만 쓸 수 있습니다");
                    setValue(date);
                } catch (DateTimeException e) {
                    throw new IllegalArgumentException("날짜는 2026-12-25처럼 적어야 합니다", e); // 스프링이 400으로 바꾼다
                }
            }
        });
    }
}
