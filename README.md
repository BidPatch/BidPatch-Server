# BidPatch Server

Spring Boot, Spring Web MVC, Spring Data JPA로 구성한 BidPatch 백엔드입니다.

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

## 예제 서류 검토 데모

`review-demo` 프로필을 켜면 기존 데모 웹에서 정상 예제 DOCX와 손상된 예제 DOCX를 각각 검토할 수 있습니다. Spring이 검토 요청을 접수하고 FastAPI 작업을 조회해 결과와 근거를 DB에 저장합니다. 데모 결과 API는 이 프로필에서만 열리며 로컬 주소에 바인딩합니다.

MySQL에 `utf8mb4`로 별도 데모 스키마 `bidpatch_review_demo`를 만들고 `BIDPATCH_DB_USER`, `BIDPATCH_DB_PASSWORD`를 설정합니다. 다른 데모 스키마 주소는 `BIDPATCH_REVIEW_DEMO_DB_URL`로 지정할 수 있습니다.

1. Spring과 Agent에 같은 `BIDPATCH_AGENT_SERVICE_TOKEN`을 설정합니다. Spring에서 `BIDPATCH_REVIEW_DEMO_ROOT`를 공유할 로컬 폴더의 절대 경로로, `BIDPATCH_REVIEW_DEMO_EXAMPLE_DOCX`를 Client의 `public/example-proof.docx` 절대 경로로 지정합니다.
2. Spring을 `./gradlew bootRun --args='--spring.profiles.active=review-demo'`로 실행합니다. 시작 시 예제 체크리스트, 검토와 지정 파일을 등록하고 공유 폴더에 `review-manifest.json`을 작성합니다.
3. Agent의 `BIDPATCH_DOCUMENT_ROOT`를 같은 공유 폴더로, `BIDPATCH_REVIEW_MANIFEST`를 그 안의 `review-manifest.json`으로 지정합니다. `BIDPATCH_AGENT_JOB_DB`는 그 폴더의 `agent.sqlite3`으로 지정합니다. Agent 저장소에서 `python -m uvicorn agent.demo_review:create_demo_app --factory --host 127.0.0.1 --port 8000`을 실행합니다. 시연용 판정을 사용하므로 LLM 키는 필요 없습니다.
4. Client에서 `VITE_REVIEW_DEMO_API_BASE_URL=http://127.0.0.1:8080/api/v1`을 설정하고 `npm run dev`로 로컬 웹을 띄웁니다. **통합 업무 시스템 개선 용역 → 검토 서류 → 예제 서류 검토**에서 확인합니다.

같은 예제를 다시 열면 저장된 결과를 불러옵니다. 시간 초과처럼 재시도 가능한 실패가 발생하면 같은 예제 버튼을 눌러 새 검토 시도를 접수할 수 있습니다. 처음부터 재생할 때는 새 로컬 데모 스키마와 작업 폴더를 사용합니다.

## 검증과 빌드

컨텍스트 테스트는 같은 환경 변수로 MySQL에 연결합니다. 검증용 스키마를 지정해 실행합니다.

```sh
./gradlew test bootJar
```

실행 가능한 JAR은 `build/libs`에 생성됩니다.
