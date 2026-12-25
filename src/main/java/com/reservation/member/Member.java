package com.reservation.member;

import java.time.LocalDateTime;
import java.util.Locale;

import com.reservation.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "members")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member extends BaseTimeEntity {

    // DB는 e와 é처럼 모양만 다른 글자를 같은 이메일로 본다. 받으면 글자를 바꿔 가며 로그인 횟수 제한을 피할 수 있어 영문, 숫자, 기호만 받는다
    static final String EMAIL_CHARS = "[!-~]*";
    static final String EMAIL_CHARS_MESSAGE = "이메일은 영문, 숫자, 기호만 쓸 수 있습니다";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String phone;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR) // MySQL ENUM이 아닌 VARCHAR로 저장 (ERD 공통 규칙)
    @Column(nullable = false)
    private Role role;

    // 노쇼 패널티로 예약이 막히는 기한. 노쇼 횟수는 저장하지 않고 예약에서 계산
    private LocalDateTime restrictedUntil;

    public Member(String email, String passwordHash, String name, String phone, Role role) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.name = name;
        this.phone = phone;
        this.role = role;
    }

    // 체험 계정과 예시 손님의 주소. 받는 사람이 없는 예시 전용 도메인이라, 보내면 되돌아오고 우리 메일이 스팸으로 분류될 수 있다
    public boolean hasMailbox() {
        return !email.toLowerCase(Locale.ROOT).endsWith("@example.com");
    }

    public void changePassword(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    // 누구인지 알 수 있는 값을 모두 지운다 (WithdrawalService)
    void withdraw(String email, String passwordHash) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.name = "탈퇴한 회원";
        this.phone = "";
    }

    public void restrictUntil(LocalDateTime until) {
        this.restrictedUntil = until;
    }

    public boolean isRestricted(LocalDateTime now) {
        return restrictedUntil != null && now.isBefore(restrictedUntil);
    }
}
