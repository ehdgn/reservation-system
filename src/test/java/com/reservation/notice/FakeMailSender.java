package com.reservation.notice;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.context.annotation.Primary;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

// 가짜 메일 서버. 받은 메일을 모아 두고, down이면 진짜처럼 실패한다
@Primary
public class FakeMailSender implements MailSender {

    public final List<SimpleMailMessage> sent = new CopyOnWriteArrayList<>();
    public volatile boolean down;

    public void reset() {
        sent.clear();
        down = false;
    }

    @Override
    public void send(SimpleMailMessage... messages) {
        if (down) throw new MailSendException("메일 서버가 멈춤");
        sent.addAll(List.of(messages));
    }
}
