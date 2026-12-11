# BidPatch Server

Spring Boot와 Spring Web MVC로 구성한 BidPatch 백엔드입니다.

## 로컬 실행

Java 21과 저장소에 포함된 Gradle Wrapper를 사용합니다.

```sh
./gradlew bootRun
```

기본 서버 포트는 `8080`입니다.

## 검증과 빌드

```sh
./gradlew test bootJar
```

실행 가능한 JAR은 `build/libs`에 생성됩니다.
