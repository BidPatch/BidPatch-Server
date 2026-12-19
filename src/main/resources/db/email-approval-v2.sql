-- CP9 사전 점검. 먼저 구버전 발송 워커를 모두 중지한다.
-- ddl-auto=update 환경의 신규 컬럼은 Hibernate가 만든다. 아래 ALTER를 중복 실행하지 않는다.
-- ENUM 또는 상태 CHECK는 기동 시 EmailOutboxSchemaMigration이 단일 MySQL 잠금 안에서 검사하고 갱신한다.
SHOW CREATE TABLE email_outbox;
SELECT status, attempt_count, COUNT(*) AS rows_to_inspect
  FROM email_outbox
 WHERE template_code = 'AUTO_REVIEW_ACTION_REQUIRED' AND status IN ('PENDING', 'SENDING')
 GROUP BY status, attempt_count;

-- ddl-auto=none 또는 validate인 기존 DB에서 아래 5개 컬럼이 모두 없을 때만 1회 적용한다.
-- ALTER TABLE email_outbox
--   ADD COLUMN approved_at DATETIME(6) NULL,
--   ADD COLUMN rejected_at DATETIME(6) NULL,
--   ADD COLUMN cancelled_at DATETIME(6) NULL,
--   ADD COLUMN simulated BIT(1) NULL,
--   ADD COLUMN revision BIGINT NOT NULL DEFAULT 0;

-- 과거 M2 미승인 행에는 승인 시각을 채우지 않는다. 워커는 재점유하지 않고 MISSING_APPROVAL로 종료한다.
-- 기존 전송 시도 건은 SMTP 결과를 별도로 확인한다. 권한·제약 문제로 기동 실패 시 발송을 정지한 채 확인한다.
