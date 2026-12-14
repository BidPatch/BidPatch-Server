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

## 검증과 빌드

컨텍스트 테스트는 같은 환경 변수로 MySQL에 연결합니다. 검증용 스키마를 지정해 실행합니다.

```sh
./gradlew test bootJar
```

실행 가능한 JAR은 `build/libs`에 생성됩니다.

## 계정 API 개발 실행

`BIDPATCH_JWT_SECRET`에는 환경별로 생성한 32바이트 이상의 난수를 Base64로 설정합니다.
`BIDPATCH_WEB_ORIGIN`에는 브라우저 주소의 정확한 출처를 지정합니다.
Vite 개발 프록시를 쓰는 경우 `http://localhost:5173`과 같이 클라이언트 주소를 사용합니다.

```sh
export BIDPATCH_JWT_SECRET="$(openssl rand -base64 32)"
export BIDPATCH_WEB_ORIGIN=http://localhost:5173
./gradlew bootRun
```

배포 시 `prod` 프로필과 환경별 `BIDPATCH_JWT_ISSUER`를 사용합니다.
웹 인증은 프런트와 같은 HTTPS 출처에서 Spring의 `/api/v1`을 프록시하며 신뢰하는 프록시에 한해서
원래 요청의 호스트와 스킴을 전달합니다. 개발·CI는 서명키 없이 기동할 수 있으며 이때 로그인과
갱신은 `503`을 반환합니다.

## 나라장터 공고 가져오기

크롬 확장이 선택한 공고번호를 보내면 Spring은 조달청 OpenAPI에서 해당 번호의 최신 차수와 제출 마감일을 확인합니다. 추적할 수 있는 공고는 로그인한 사용자의 목록에 등록합니다. [조달청 입찰공고정보서비스](https://www.data.go.kr/data/15129394/openapi.do)

- `BIDPATCH_G2B_SERVICE_KEY`에 활용 승인된 공공데이터포털 인증키를 설정합니다. 인증키는 Spring 환경에 보관합니다.
- `BIDPATCH_STORAGE_ROOT`는 OpenAPI 응답에서 추출한 공개 메타데이터 JSON을 보존할 저장소 경로입니다. 기본값은 `./storage`입니다.
- `BIDPATCH_API_ORIGINS`가 필요한 개발 환경에서는 설치된 실사용 확장의 `chrome-extension://<확장 ID>`를 등록합니다. 웹 주소는 `BIDPATCH_WEB_ORIGIN`으로 설정합니다.

`POST /api/v1/tracked-notice-imports`는 `Idempotency-Key`와 `candidates`를 받아 작업을 등록하고, 결과 ID를 `202`로 반환합니다. `GET /api/v1/tracked-notice-imports/{importId}`에서 그 계정의 결과를 확인합니다. `GET /api/v1/tracked-notices`는 확인된 공고명, 차수, 마감일을 `publicMetadata`에 표시합니다. 원문 수집과 체크리스트 생성은 후속 단계이며, 원문 버전이 생길 때까지 `latestVersion`은 `null`입니다.

실사용 확장은 [Client의 확장 설치 안내](https://github.com/BidPatch/BidPatch-Client/pull/9)에 따라 `dist`를 로드하고 이 Spring을 바라보게 빌드합니다. 현재 진행 중인 공개 공고로 등록을 검증하고, 종료된 공고에서는 추적 목록이 추가되지 않는지 확인합니다.
