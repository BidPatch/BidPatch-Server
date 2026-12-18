-- 3단계 이메일 알림: 기존 계정의 이메일 알림 수신 설정을 켠다.
-- 엔티티가 DEFAULT TRUE로 컬럼을 추가하므로 보통은 필요 없다.
-- 컬럼이 DEFAULT 없이 추가돼 기존 행이 FALSE가 된 경우에만, 컬럼 추가 직후(사용자가 설정을 바꾸기 전) 한 번 실행한다.
-- 사용자가 직접 끈 설정까지 켜므로 그 뒤에는 실행하지 않는다.
UPDATE users SET email_notifications_enabled = TRUE;
