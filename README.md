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

Agent에 공고와 검토 원본을 제공하려면 [읽기 뷰 설정](docs/agent-read-views.md)을 참고하세요.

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
