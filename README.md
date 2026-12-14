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

통합 테스트는 지정한 MySQL 스키마에 연결합니다. 계정 API 테스트는 Docker의 Testcontainers로 Redis를 실행합니다.

```sh
./gradlew test bootJar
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

로그인은 액세스 JWT와 리프레시 JWT, 액세스 만료 시각을 JSON으로 반환합니다. 갱신은 본문의 `refreshToken`을 검증해 액세스 JWT만 다시 발급합니다. 로그아웃과 내 계정 조회는 액세스 JWT를 Bearer 헤더에 넣습니다. 로그아웃하면 해당 계정의 리프레시 토큰과 액세스 토큰이 모두 폐기됩니다.

배포 시 `prod` 프로필과 환경별 `BIDPATCH_JWT_ISSUER`를 사용합니다. 개발·CI는 서명키 없이 기동할 수 있으며 이때 로그인과 갱신은 `503`을 반환합니다. Redis 인증으로 전환할 때 기존 로그인 사용자는 다시 로그인합니다.
