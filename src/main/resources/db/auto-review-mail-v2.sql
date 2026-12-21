-- CP11 운영 전환용 수동 점검. 자동 실행하지 않는다. 구버전 서버·워커를 모두 중지한 뒤 사용한다.
-- 인앱 알림 유형과 구 메일 코드가 같다. email_outbox의 구 메일 코드만 격리한다.
SELECT id, template_code, status, attempt_count, revision, locked_until
  FROM email_outbox
 WHERE status IN ('WAITING_APPROVAL', 'PENDING', 'SENDING')
   AND (template_code IN ('AUTO_REVIEW_ACTION_REQUIRED', 'AUTO_REVIEW_ACTION_REQUIRED_V2')
        OR (template_code = 'REVISION_READY' AND text_body LIKE '%메일 초안을 검토하고 승인%'))
 ORDER BY id;

-- 검토한 미시도 구 M2의 ID와 revision을 지정한 경우에만 한 건씩 적용한다.
-- 동일 행에 재실행하면 갱신 건수가 0이다. 시도 기록이 있는 행과 발송 중인 행은 재발송하지 않는다.
-- START TRANSACTION;
-- UPDATE email_outbox
--    SET status = 'SKIPPED', last_error = 'AUTO_POLICY_CHANGED',
--        updated_at = UTC_TIMESTAMP(6), revision = revision + 1
--  WHERE id = :reviewed_id AND revision = :reviewed_revision
--    AND template_code = 'AUTO_REVIEW_ACTION_REQUIRED'
--    AND status IN ('WAITING_APPROVAL', 'PENDING')
--    AND attempt_count = 0 AND sent_at IS NULL AND locked_until IS NULL;
-- SELECT ROW_COUNT();
-- 의도한 행 한 건만 바뀌었을 때 COMMIT하고 그 외에는 ROLLBACK한다.
