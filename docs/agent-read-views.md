# Agent 읽기 뷰 설정

Spring을 먼저 시작해 Hibernate가 제품 테이블을 준비하도록 합니다. 그다음 MySQL 스키마 소유자 계정으로 [읽기 뷰 SQL](../src/main/resources/db/ai-read-views-v1.sql)을 적용합니다. 뷰 정의는 테이블을 조회할 수 있는 서비스 계정 소유로 유지합니다.

```sh
mysql --host=127.0.0.1 --user=bidpatch --password bidpatch < src/main/resources/db/ai-read-views-v1.sql
```

실제 스키마 이름과 계정에 맞춰 접속 옵션을 바꿉니다. Agent 전용 DB 계정을 준비한 후 그 계정에는 아래 뷰에 대한 SELECT 권한을 부여합니다. 계정 생성과 비밀번호는 환경의 DB 관리 절차를 따릅니다.

```sql
GRANT SELECT ON bidpatch.ai_notice_versions_v1 TO 'bidpatch_agent'@'localhost';
GRANT SELECT ON bidpatch.ai_notice_attachments_v1 TO 'bidpatch_agent'@'localhost';
GRANT SELECT ON bidpatch.ai_checklists_v1 TO 'bidpatch_agent'@'localhost';
GRANT SELECT ON bidpatch.ai_checklist_items_v1 TO 'bidpatch_agent'@'localhost';
GRANT SELECT ON bidpatch.ai_reviews_v1 TO 'bidpatch_agent'@'localhost';
GRANT SELECT ON bidpatch.ai_review_documents_v1 TO 'bidpatch_agent'@'localhost';
```

## 원본 저장 계약

- `notice_versions.document_ref`는 공유 원본 저장소 루트에 상대적인 공고 본문 키입니다. Agent는 PDF·DOCX를 처리하며, 확장자가 없는 공고 본문 키는 파일 내용을 읽어 형식을 확인합니다.
- `notice_attachments.storage_key`와 `documents.storage_key`도 같은 루트를 기준으로 해석합니다. Spring은 원본과 메타데이터를 저장한 뒤 분석을 접수합니다. Agent는 저장소를 읽기 전용으로 사용합니다.
- 검토의 파일 집합은 `review_documents`에 저장된 문서 ID로 정해집니다. 활성 보완본 여부나 논리 삭제 여부와 무관하게 이미 지정된 파일의 키를 사용하므로, 과거 검토에 필요한 원본은 같은 키로 보관합니다.
- 검토의 체크리스트가 추적 공고와 연결되지 않으면 해당 검토는 조회되지 않습니다. 다른 추적 항목의 파일이 잘못 연결되면 파일 정보가 빈 행을 반환해 입력 오류를 드러냅니다.
