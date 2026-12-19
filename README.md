# BidPatch Server

Spring Boot, Spring Web MVC, Spring Data JPA로 구성한 BidPatch 백엔드입니다.

## 체크포인트 9 독립 실행

JDK 21과 Docker가 있으면 저장소 루트에서 `./gradlew cp9Replay`를 실행합니다. 테스트 전용 MySQL·Redis와 가상 PDF만 사용합니다. 결과는 `build/reports/cp9/<runId>/index.md`에서 확인하세요. [재현·선택형 유료 실행·배포 주의사항](docs/cp9.md)을 먼저 읽어 주세요.

## 로컬 실행

Java 21, 저장소의 Gradle Wrapper, MySQL을 사용합니다. MySQL에 `utf8mb4` 데이터베이스를 만들고, 해당 스키마에 테이블을 생성·수정할 수 있는 계정을 설정합니다. 애플리케이션 시작 시 Hibernate가 엔티티 매핑을 기준으로 테이블을 생성하거나 갱신합니다.

| 환경 변수 | 기본값 |
| --- | --- |
| `BIDPATCH_DB_URL` | `jdbc:mysql://127.0.0.1:3306/bidpatch?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` |
| `BIDPATCH_DB_USER` | `bidpatch` |
| `BIDPATCH_DB_PASSWORD` | 빈 값 |

```sh
./gradlew bootRun
```

기본 서버 포트는 `8080`입니다.

Agent에 공고와 검토 원본을 제공하려면 [읽기 뷰 설정](docs/agent-read-views.md)을 참고하세요.

## 검증과 빌드

일부 회귀 테스트는 지정한 스키마에서 메일 대기열을 비우고 제약을 변경합니다. 개발용 DB에 연결한 상태로 전체 `test` 작업을 실행하지 마세요. JDK 21, 로컬 Docker 엔진, Python 3.9 이상을 준비하고 아래 명령으로 [9-A 통합 검증](docs/cp9.md)을 실행하세요.

```sh
python3 scripts/verify_cp9_spring.py
```

실행 가능한 JAR은 `build/libs`에 생성됩니다.

## 계정 API 개발 실행

서버는 회원가입과 로그인에 MySQL을 사용하고, 로그인 이후의 JWT 갱신과 폐기에 Redis를 사용합니다. Redis를 실행하고 아래 환경 변수를 설정합니다.

| 환경 변수 | 기본값 |
| --- | --- |
| `BIDPATCH_REDIS_HOST` | `127.0.0.1` |
| `BIDPATCH_REDIS_PORT` | `6379` |
| `BIDPATCH_REDIS_PASSWORD` | 빈 값 |
| `BIDPATCH_REDIS_SSL` | `false` |

`BIDPATCH_JWT_SECRET`에는 환경별로 생성한 32바이트 이상의 난수를 Base64로 설정합니다. `BIDPATCH_WEB_ORIGIN`에는 허용할 웹 출처를 지정하고, 추가 출처는 쉼표로 구분해 `BIDPATCH_API_ORIGINS`에 지정합니다.

```sh
export BIDPATCH_JWT_SECRET="$(openssl rand -base64 32)"
export BIDPATCH_WEB_ORIGIN=http://localhost:5173
./gradlew bootRun
```

로그인은 기본적으로 액세스 JWT와 리프레시 JWT, 액세스 만료 시각을 JSON으로 반환하고, 갱신은 본문의 `refreshToken`을 검증해 액세스 JWT만 다시 발급합니다. 웹 클라이언트(`X-BidPatch-Client: web` 헤더와 허용 `Origin`)로 요청하면 로그인 시 `bidpatch_refresh` `HttpOnly` 쿠키(`SameSite=Lax`, `Path=/api/v1/auth`, `Secure`는 `BIDPATCH_AUTH_COOKIE_SECURE`로 제어·기본 `false`)를 발급하고 JSON 본문에서는 `refreshToken`을 생략합니다. 웹 갱신은 빈 본문과 쿠키로 새 액세스 JWT를 발급하며, 웹 로그아웃은 Bearer 인증으로 Redis 상태를 폐기하고 쿠키를 만료(`Max-Age=0`)합니다. 로그아웃과 내 계정 조회는 액세스 JWT를 Bearer 헤더에 넣으며, 로그아웃하면 해당 계정의 리프레시 토큰과 액세스 토큰이 모두 폐기됩니다.

배포 시 `prod` 프로필과 환경별 `BIDPATCH_JWT_ISSUER`를 사용합니다. 개발·CI는 서명키 없이 기동할 수 있으며 이때 로그인과 갱신은 `503`을 반환합니다. Redis 인증으로 전환할 때 기존 로그인 사용자는 다시 로그인합니다.

## 회원가입 이메일 인증과 메일 발송

회원가입은 이메일로 받은 6자리 인증코드를 확인한 뒤에만 완료됩니다. 인증 전에는 계정을 만들지 않습니다.

1. `POST /api/v1/auth/email-verifications` `{ "email" }` → `202` (`expiresAt` 10분, `resendAvailableAt` 60초). 같은 이메일로 다시 호출하면 이전 코드를 무효로 하고 새 코드를 보냅니다.
2. `POST /api/v1/auth/email-verifications/verify` `{ "email", "code" }` → `200` `{ "verificationToken", "expiresAt" }` (토큰 30분).
3. `POST /api/v1/auth/signup` `{ "name", "email", "password", "verificationToken" }` → `201`. `users.email_verified_at`을 기록하고 토큰을 소비합니다.

| 상황 | 응답 |
| --- | --- |
| 이미 가입된 이메일 | `409 EMAIL_ALREADY_EXISTS` |
| 재발송 60초 이내 · 이메일당 24시간 10회 · IP당 1시간 20회 초과 | `429 RATE_LIMIT_EXCEEDED` + `Retry-After` |
| SMTP 발송 실패 (코드·쿨다운을 되돌려 바로 다시 요청 가능) | `503 MAIL_DELIVERY_FAILED` |
| 코드 불일치 | `400 EMAIL_VERIFICATION_CODE_MISMATCH` + `remainingAttempts` |
| 5번째 불일치 (코드 삭제) | `429 EMAIL_VERIFICATION_ATTEMPTS_EXCEEDED` |
| 코드 만료·삭제·미발송 | `410 EMAIL_VERIFICATION_EXPIRED` |
| 가입 시 토큰 없음·만료·다른 이메일 | `400 EMAIL_VERIFICATION_REQUIRED` |

인증 상태는 Redis(`bidpatch:email-verification:*`, `bidpatch:email-verified:*`)에 보관하며, 키에는 이메일 SHA-256을 쓰고 코드와 토큰은 해시로만 저장합니다.

### 메일 발송 설정

`BIDPATCH_MAIL_ENABLED=false`(기본값)이면 SMTP 대신 메일 본문을 서버 로그(`LoggingEmailSender`)에 남깁니다. 로컬 반복 테스트와 CI는 이 모드를 사용합니다. 실제 발송은 아래 값을 Git에서 제외된 로컬 `application.properties` 또는 환경 변수로 설정합니다.

| 환경 변수 | Gmail | Naver |
| --- | --- | --- |
| `BIDPATCH_MAIL_ENABLED` | `true` | `true` |
| `BIDPATCH_MAIL_HOST` | `smtp.gmail.com` | `smtp.naver.com` |
| `BIDPATCH_MAIL_PORT` | `587` | `465` |
| `BIDPATCH_MAIL_STARTTLS` | `true` | `false` |
| `BIDPATCH_MAIL_SSL` | `false` | `true` |
| `BIDPATCH_MAIL_USERNAME` | Gmail 주소 | 네이버 메일 주소 |
| `BIDPATCH_MAIL_PASSWORD` | 앱 비밀번호(2단계 인증 필요) | 네이버 메일 POP3/SMTP 사용 설정 후 비밀번호 또는 애플리케이션 비밀번호 |
| `BIDPATCH_MAIL_FROM` | 로그인 계정과 같은 주소 | 로그인 계정과 같은 주소 |

`BIDPATCH_MAIL_FROM_NAME`의 기본값은 `BidPatch`입니다. `prod` 프로필에서는 `BIDPATCH_MAIL_ENABLED=true`와 발신 주소가 없으면 기동하지 않습니다.

`BIDPATCH_EMAIL_VERIFICATION_REQUIRED=false`로 두면 토큰 없이 가입하고 `email_verified_at`은 비워 둡니다. 비상 우회용이며 `prod`에서는 기동하지 않습니다.

### 기존 계정 일괄 인증

이메일 인증 도입 전 계정은 `email_verified_at`이 비어 있습니다. 새 버전으로 한 번 기동해 컬럼이 생긴 뒤 `src/main/resources/db/email-verification-backfill-v1.sql`을 한 번 실행합니다.

```sh
mysql -h 127.0.0.1 -P 3307 -u bidpatch -p bidpatch < src/main/resources/db/email-verification-backfill-v1.sql
```

## 나라장터 공고 가져오기

로그인한 사용자가 웹의 내 공고에 나라장터 입찰공고번호를 입력하면 Spring은 조달청 OpenAPI에서 해당 번호의 최신 차수와 제출 마감일을 확인합니다. 추적할 수 있는 공고는 로그인한 사용자의 목록에 등록합니다. [조달청 입찰공고정보서비스](https://www.data.go.kr/data/15129394/openapi.do)

- `BIDPATCH_G2B_SERVICE_KEY`에 활용 승인된 공공데이터포털 인증키를 설정합니다. 인증키는 Spring 환경에 보관합니다.
- `BIDPATCH_STORAGE_ROOT`는 수집한 공고문과 첨부 원본을 보관하는 저장소 경로입니다. 기본값은 `./storage`입니다.
- 웹 주소는 `BIDPATCH_WEB_ORIGIN`으로 설정합니다.

`POST /api/v1/tracked-notice-imports`는 `Idempotency-Key`와 `candidates`를 받아 작업 ID를 `202`로 반환합니다. 워커는 공고를 추적 목록에 등록하고 원본을 가져옵니다. 가입한 사용자는 `GET /api/v1/tracked-notice-imports/{importId}`에서 자기 작업 결과를 확인할 수 있습니다.

추적 목록과 상세는 `latestVersion`을 통해 마지막으로 저장된 공고명·공식 차수·기관·마감일을 제공합니다. 최초 원본 수집 전에는 공고번호와 수집 상태를 제공합니다. 이후 버전을 수집하는 동안에는 이전에 저장된 버전도 조회할 수 있습니다. `GET /api/v1/tracked-notices/{id}/versions`에서 버전 이력과 첨부를 조회합니다.

원본을 내려받을 때 첨부 목록은 조달청 첨부 전용 API(`getBidPblancListInfoAtchFileInfo02`, 업무구분 `bsnsDivCd` 물품 `1`·외자 `2`·공사 `3`·용역 `5`)에서 가져옵니다. 일반 공고 조회의 첨부 10칸(`ntceSpecDocUrl1`~`10`)에만 있는 링크도 더해 11번째 이후 첨부까지 보관하고, 첨부 행에 문서구분(`document_kind`, 예: `공고서`·`과업지시서`)과 순번(`source_sequence`)을 남깁니다. 공고문은 문서구분 `공고서` → `공고서(변환본)` → 파일명 순으로 고릅니다. 전용 API가 응답하지 않거나 목록이 불완전하면 일부만 저장하지 않고 재시도 가능한 `NOTICE_ATTACHMENT_LIST_UNAVAILABLE`로 끝내며, 전용 API에 첨부가 없으면(취소공고 등) 일반 조회 칸으로 목록을 만듭니다. 전용 API는 원본을 내려받을 때만 호출하므로 매시간 상태 확인의 호출 수는 늘지 않습니다.

가져오기 결과의 `observedRevision`은 사용자가 전달한 차수, `confirmedRevision`은 OpenAPI에서 확인한 차수, `collectedRevision`은 실제 원본과 함께 저장된 차수입니다. 기존 응답의 `officialRevision`은 `collectedRevision`과 같습니다. 수집 가능한 공고문을 확인할 수 없거나 원본 저장이 실패한 경우에는 이전에 저장된 버전과 실패 상태를 제공합니다.

웹에서 공고번호로 직접 등록합니다. 공고 수집에 성공하면 최초 체크리스트를 자동으로 예약하므로 실제 Agent 연결 시 모델 비용이 발생할 수 있습니다. 현재 진행 중인 공개 공고로 등록을 검증하고, 종료된 공고에서는 추적 목록이 추가되지 않는지 확인합니다.

## AI Agent 체크리스트·정정 비교·서류 검토 분석 연동

공고의 최초 버전(V1)이 저장되면 `checklists(QUEUED)`와 1차 `analysis_attempts(QUEUED)`가 함께 생성됩니다. 정정공고(V2+)가 감지되면 `notice_changes(QUEUED)`·새 `checklists(QUEUED)`·`analysis_attempts(QUEUED)`가 함께 생성되고, 정정 비교 완료 직후 유효한 업로드 서류가 있는 활성 추적 공고에 대해 서버가 자동으로 `DOCUMENT_REVIEW` 재검토를 예약합니다. 체크리스트가 `READY` 상태이고 유효한 업로드 서류가 1건 이상 있을 때 `POST /api/v1/tracked-notices/{trackedNoticeId}/review-results`를 호출하면 현재 문서 집합 해시 기준으로 `reviews(QUEUED)`·`review_documents`·`analysis_attempts(QUEUED)`가 예약됩니다. 아래 환경 변수가 모두 설정된 경우 `AnalysisAttemptWorker`가 FastAPI `/internal/v1/analyses`에 `INITIAL_CHECKLIST`, `REVISION`, `DOCUMENT_REVIEW`를 비동기로 접수하고 결과를 폴링·검증해 반영합니다.

| 환경 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `BIDPATCH_AGENT_BASE_URL` | 빈 값 | FastAPI AI Agent 기본 주소 (예: `http://127.0.0.1:8000`) |
| `BIDPATCH_AGENT_SERVICE_TOKEN` | 빈 값 | FastAPI와 공유하는 내부 API Bearer 서비스 토큰 |

두 환경 변수가 비어 있으면 분석 워커는 외부 호출을 수행하지 않습니다. 생성 상태와 완료된 요건은 `GET /api/v1/tracked-notices/{trackedNoticeId}/checklist`로, 정정 이력·전후 비교는 `GET /api/v1/tracked-notices/{trackedNoticeId}/changes`로, 서류 검토 상태·항목별 결과·이력은 `GET /api/v1/tracked-notices/{trackedNoticeId}/review-results`로 조회합니다. AI Agent 쪽 DB 입력 설정은 [Agent 읽기 뷰 설정](docs/agent-read-views.md)을 따릅니다.

## 정정공고 정기 모니터링

`NoticeRevisionMonitorService`는 `BIDPATCH_G2B_SERVICE_KEY`가 설정된 경우 활성 추적 공고(`ACTIVE`/`UNKNOWN`) 전체를 매시간(`bidpatch.revision-monitor.cron`, 기본 `0 0 * * * *`, `Asia/Seoul`) 공고당 1회씩 확인합니다. 공식 차수·메타데이터 변경이 감지되거나 정기 실물 검증 주기(평소 7일 · 마감 24시간 이내 공고는 24시간)가 경과해 스냅샷 변경이 확인되면 새 공고 버전과 첨부를 저장하고 `REVISION` 분석을 예약합니다. 원본을 다시 받았는데 파일과 주요 값이 그대로면 새 버전을 만들지 않고 최신 버전의 메타데이터 지문(`source_metadata_hash`)만 갱신해, 파일과 무관한 값(`chgDt` 등)만 바뀐 공고를 다음 확인에서 다시 받지 않습니다. `bidpatch.revision-monitor.enabled=false`로 스케줄러를 끌 수 있습니다.

## 데모 녹화용 과거 공고 재생 (`demo` 프로필)

마감이 지난 실제 변경공고로 "원공고 등록 → 정정 감지 → 비교·재검토"를 녹화할 때 씁니다. `SPRING_PROFILES_ACTIVE=demo`로 띄우면 [`application-demo.properties`](src/main/resources/application-demo.properties)가 적용됩니다. 기본 프로필의 동작은 바뀌지 않습니다.

- `BIDPATCH_DEMO_STATUS_REFERENCE_TIME`(기본 `2026-10-15T09:00:00+09:00`): 조달청 공고의 진행·종료 판정만 이 시각 기준으로 합니다. 원공고(`000`) 마감보다 앞서야 합니다. 마감 리마인더·메일·분석 만료·세션은 실제 시각을 그대로 씁니다.
- `BIDPATCH_DEMO_REVISION_CAPS`(기본 `R26BK01767164=000`): `공고번호=차수`를 쉼표로 이어 적습니다. 상한보다 높은 차수는 아직 공고되지 않은 것으로 보고 숨깁니다.
- 정정 정기 확인 cron과 마감 리마인더는 꺼집니다. 정정은 아래 API로 원할 때만 확인합니다.

| 요청 | 동작 |
| --- | --- |
| `GET /api/v1/demo/replay` | 판정 기준 시각과 차수 상한 조회 |
| `DELETE /api/v1/demo/replay/notices/{noticeNumber}/revision-cap` | 상한 해제(다음 차수가 보이게 됨) |
| `PUT /api/v1/demo/replay/notices/{noticeNumber}/revision-cap` `{"revision":"000"}` | 상한 다시 걸기 |
| `POST /api/v1/demo/replay/notices/{noticeNumber}/revision-check` | 로그인 사용자가 추적 중인 공고의 정정 확인을 즉시 1회 실행하고 `outcome`(예: `NEW_VERSION_SAVED`) 반환 |

모두 로그인이 필요하며, `demo` 프로필이 아니면 이 API는 없습니다. 웹은 `VITE_DEMO_NOW`를 같은 시각으로 맞춰야 마감·D-day·캘린더가 재생 시점 기준으로 보입니다.

## 주기 작업

모든 주기 작업의 실행 시점(`@Scheduled`)은 `scheduler` 패키지에 모여 있고, 작업 내용은 각 기능의 워커·서비스에 있습니다. `BIDPATCH_SCHEDULING_ENABLED=false`(`bidpatch.scheduling.enabled`)로 모든 주기 작업을 한 번에 끌 수 있습니다. 실공고로 로컬 검증할 때처럼 메일·정정 감시·리마인더가 돌면 안 되는 경우에 씁니다. 작업별 켜기 속성도 그대로 쓸 수 있습니다.

| 트리거 | 작업 | 주기 속성(기본값) | 작업별 켜기 |
| --- | --- | --- | --- |
| `AnalysisScheduler` | AI 분석 시도 전송·결과 폴링(`AnalysisAttemptWorker`) | `bidpatch.analysis.poll-delay-ms`(2초) | AI Agent 주소·서비스 토큰 설정 시 |
| `NoticeImportScheduler` | 공고 가져오기 처리(`NoticeImportWorker`) | `bidpatch.import.poll-delay-ms`(2초) | 조달청 인증키 설정 시 |
| `NoticeRevisionScheduler` | 정정공고 정기 확인(`NoticeRevisionMonitorService`) | `bidpatch.revision-monitor.cron`(매시 0분) | `bidpatch.revision-monitor.enabled` |
| `DeadlineReminderScheduler` | 마감 24시간 전 리마인더(`DeadlineReminderService`) | `bidpatch.deadline-reminder.cron`(매시 10분) | `bidpatch.deadline-reminder.enabled` |
| `EmailOutboxScheduler` | 메일 발송(`EmailOutboxWorker`)과 완료 행 정리 | `bidpatch.mail.outbox.poll-delay-ms`(5초), `bidpatch.mail.outbox.cleanup-cron`(매일 04:30) | `bidpatch.mail.outbox.enabled` |

cron은 모두 `Asia/Seoul` 기준입니다. 서버를 여러 대 띄우면 정정 감시와 마감 리마인더가 인스턴스마다 실행되므로, 그 전에 분산 잠금을 이 패키지에 붙여야 합니다.

## 차수별 사용자 제출 완료 표시

사용자가 나라장터에서 직접 제출한 뒤 BidPatch에 기록하는 표시 상태는 `submission_marks(tracked_notice_id, official_revision, unit_code)`에 저장됩니다. `GET /api/v1/tracked-notices/{trackedNoticeId}/submission-statuses`로 선택한 공고 버전의 제출 단위와 표시 상태를 조회하고, `PUT /api/v1/tracked-notices/{trackedNoticeId}/submission-statuses/{unitCode}`로 완료 표시(`markedSubmitted: true`) 또는 취소(`false`)를 기록합니다. 같은 공식 차수 내 스냅샷 버전이 바뀌어도 표시를 유지하며, 새 공식 차수가 생성되면 `제출 여부 미확인`으로 시작합니다.

웹은 저장 시 `?requireLatest=true`를 붙입니다. 서버는 해당 공고를 잠근 뒤 최신 저장 버전과 요청한 `noticeVersionId`를 대조합니다. 같은 공식 차수라도 더 최근 저장 버전이 있으면 표시와 해제를 모두 중단하고 409(`SUBMISSION_CHANGED`)를 반환합니다. 이 옵션을 생략하거나 `false`로 지정한 기존 호출은 이전 버전의 표시도 관리할 수 있습니다.

## 인앱 알림

체크리스트 생성 완료·실패, 정정공고 반영·실패, 수동·정정 자동 서류 검토 완료·보완 필요·실패, 최초 원문 수집 실패, 마감 24시간 전 리마인더(`DEADLINE_APPROACHING`)가 확정되면 커밋 직후 `notifications` 테이블에 사용자별 알림이 멱등 키(`dedup_key`) 기준으로 저장됩니다.

- `GET /api/v1/notifications` (`?unreadOnly=`, `?limit=`, `?cursor=`): 최신순 커서 페이징 목록과 `unreadCount` 조회
- `GET /api/v1/notifications/unread-count`: 미읽음 개수와 최신 알림 ID(`latestNotificationId`) 경량 폴링 조회
- `PATCH /api/v1/notifications/{notificationId}/read`: 단건 읽음 처리 (멱등)
- `POST /api/v1/notifications/read-all`: 내 미읽음 알림 전체 읽음 처리

- `GET /api/v1/notifications/{notificationId}/email`은 본인 보완 메일의 수신자 마스킹, 평문, 상태와 허용 동작을 반환합니다.
- `PATCH /api/v1/notifications/{notificationId}/email`은 `{"action":"APPROVE","revision":0}` 형태로 결정합니다. 거절은 `REJECT`, 승인 후 유예 시간 안의 취소는 `CANCEL`입니다. 최신 상태와 충돌하면 409, 본인 소유 초안이 없으면 404입니다. 응답의 `simulated`는 대역 여부입니다.

## 이메일 알림

인앱 알림 중 아래 세 종류에 이메일을 지원합니다. 정정 후 보완 메일은 본인이 초안별로 승인해야 합니다. 이메일 인증을 마쳤고 수신 설정을 켠 사용자만 받습니다. 새 계정과 기존 계정 모두 기본값은 켬입니다.

| 메일 | 보내는 때 | 링크 탭 |
| --- | --- | --- |
| 정정공고 반영 | 정정 비교가 끝나면 추적 중인 사용자마다 | 변경 이력 |
| 정정 후 서류 보완 필요 | 자동 재검토 결과 보완 필요·미확인 항목이 있으면 초안을 생성하고, 본인이 승인한 뒤 30초가 지나면 발송 가능 | 체크리스트 |
| 마감 D-1 | 매시 10분(KST), 24시간 안의 입찰 마감·항목별 제출 기한을 추적 공고마다 묶어서. 미제출 단위가 있거나, 보완 필요가 남았거나, 제출 여부를 알 수 없을 때만 | 제출 표시 |

- `PATCH /api/v1/users/me/notification-preferences` (`{"emailNotificationsEnabled": false}`)로 수신을 끄고 켭니다. `GET /api/v1/users/me`의 `user.emailNotificationsEnabled`로 현재 값을 봅니다.
- 메일은 인앱 알림과 같은 트랜잭션에서 `email_outbox`에 쌓이고, 발송 워커가 5초마다 최대 10건을 보냅니다. 실패하면 1분·5분·15분·1시간 뒤 다시 보내고 5번 실패하면 멈춥니다. 보내기 직전에 수신 설정·추적 여부·만료(마감 리마인더는 마감 시각)를 다시 확인합니다. 완료된 행은 30일 뒤 지웁니다.
- 한 번 알린 마감 시각은 `deadline_reminders`에 남겨 다시 알리지 않습니다. 정정으로 새 기한이 생기면 그 기한만 새로 알립니다.
- 메일에는 공고명·항목 제목·변경 요약만 넣고 업로드 서류 원문과 근거 발췌문은 넣지 않습니다.
- 모든 메일은 `src/main/resources/mail/layout.html` 틀(로고·라벨·제목·본문 카드·바닥글)을 함께 씁니다. 로고 `mail/bidpatch-mark.png`는 외부 이미지 주소 없이 메일에 인라인(CID)으로 첨부됩니다. 텍스트 본문도 함께 보내 HTML을 끈 메일 앱에서도 읽을 수 있습니다.
- 디자인 확인용 미리보기: `MAIL_PREVIEW_DIR=/tmp/bidpatch-mail ./gradlew test --tests '*MailPreviewWriter'`를 실행하면 메일 4종의 HTML을 그 폴더에 씁니다.
- 기동할 때 `notifications.type`의 CHECK 제약이 현재 알림 종류를 모두 허용하도록 맞춥니다. Hibernate `ddl-auto=update`는 이 제약을 고치지 않기 때문입니다.

| 환경 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `BIDPATCH_WEB_BASE_URL` | `BIDPATCH_WEB_ORIGIN` | 메일 버튼이 여는 웹 주소. 비어 있으면 버튼을 넣지 않고, `prod`에서는 필수 |
| `BIDPATCH_MAIL_OUTBOX_ENABLED` | `true` | 발송 워커 실행 여부 |
| `BIDPATCH_MAIL_OUTBOX_POLL_DELAY_MS` | `5000` | 발송 워커 간격 |
| `BIDPATCH_DEADLINE_REMINDER_ENABLED` | `true` | 마감 리마인더 실행 여부 |

`BIDPATCH_MAIL_ENABLED=false`이면 대기열의 메일도 서버 로그에만 남습니다.
