-- 회원가입 이메일 인증 도입 시 기존 계정을 일괄 인증 처리한다.
-- users.email_verified_at 컬럼이 생성된 뒤(새 서버 버전 첫 기동 후) 한 번 실행한다.
-- bidpatch.auth.email-verification.required=false로 만든 계정까지 인증 처리되므로 그 기간에는 실행하지 않는다.
UPDATE users
SET email_verified_at = UTC_TIMESTAMP(6)
WHERE email_verified_at IS NULL;
