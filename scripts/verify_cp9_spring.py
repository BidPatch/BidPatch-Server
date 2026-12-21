"""Spring-only CP9 verification. No model, SMTP or developer database access."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
import xml.etree.ElementTree as ET
from contextlib import contextmanager

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
REPLAYS = BUILD / "reports/cp9"
AUTO_MAIL_CASES = {
    "AUTO_SENT": {"approvalRequests": 0, "m2": 1, "senderCalls": 1, "status": "SENT"},
    "OPT_OUT": {"senderCalls": 0, "reason": "NOTIFICATIONS_DISABLED"},
    "STALE_REVIEW": {"senderCalls": 0, "reason": "REVIEW_NO_LONGER_APPLICABLE"},
    "DEDUPLICATED": {"notifications": 1, "m2": 1, "senderCalls": 1},
}
REQUIRED = {
    "S01": ["V1", "MANUAL", "AUTO", "REPLACEMENT"], "S02": ["REPEAT"],
    "S03": ["DOWNLOAD"], "F01": ["OUTAGE"], "S06": ["SATISFIED", "NEEDS_CONFIRMATION"],
    "S07": [*'ABCDE', "REPLACED"], "S08": list(AUTO_MAIL_CASES),
}
SUITES = {"DeadlineReminderServiceTests", "AutoReviewEmailIntegrationTests"}
REGRESSION = SUITES | {"AutoReviewEmailTests", "EmailOutboxWorkerTests", "NotificationApiTests",
                       "SubmissionStatusApiTests", "AgentReadViewsTests", "SchedulingConfigTest",
                       "EmailOutboxUpgradeTests", "NoticeHourlyCheckIntegrationTests", "NotificationDispatchServiceTest"}
CRITICAL_TESTS = {
    "NoticeHourlyCheckIntegrationTests": {"checksSharedTargetOnceAndStopsWhenTheLastTrackerLeaves"},
    "EmailOutboxUpgradeTests": {"upgradesPopulatedLegacyQueueAndRestartsWithoutReplayingLegacyMail"},
    "NotificationDispatchServiceTest": {"keepsInAppNotificationWhenQueueingMailFails"},
    "AutoReviewEmailIntegrationTests": {
        "outboxConstraintFailureKeepsOneInAppNotificationEvenAfterRedelivery",
        "sendsImmediatelyWithoutApproval",
        "optOutAndBackInDoesNotRevivePendingMail",
        "replacementBeforeClaimSkipsStaleReview",
        "repeatedEventAndConcurrentWorkersSendOnlyOnce",
        "workerSkipsRowWhileOptOutOwnsItsLock",
        "optOutDoesNotRecallMailAlreadyHandedToSender",
    },
    "NotificationApiTests": {"sendsRevisionAndAutoReviewWithoutExposingMailOrAcceptingDecisions"},
}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def source_digest():
    digest = hashlib.sha256()
    for folder in ["src", "gradle", "scripts", "build.gradle", "settings.gradle", "gradlew"]:
        base = ROOT / folder
        for file in sorted(base.rglob("*") if base.is_dir() else [base]):
            if file.is_file() and "__pycache__" not in file.parts:
                digest.update(str(file.relative_to(ROOT)).encode() + b"\0")
                digest.update(hashlib.sha256(file.read_bytes()).digest())
    return digest.hexdigest()


def report(directory):
    key = directory.name
    require((directory / "COMPLETE").read_text().strip() == key and (directory / "index.md").is_file(),
            "실행 완료 표시 또는 색인이 없습니다.")
    summary = json.loads((directory / "summary.json").read_bytes())
    require(type(summary.get("schemaVersion")) is int and summary["schemaVersion"] == 2
            and summary["runId"] == key and summary["mode"] == "spring-fixture"
            and summary["smtp"] == "stub" and summary["noticeSource"] == "synthetic-000-001"
            and summary["PASS"] == summary["events"] == 19 and not summary["FAIL"] and not summary["INCOMPLETE"],
            "Spring 모의 실행 요약 불일치")
    seen, results = set(), {}
    for line in (directory / "decisions.jsonl").read_bytes().splitlines():
        event = json.loads(line)
        case = (event["scenarioId"], event["variant"])
        expected, actual = event["expected"], event["observed"]
        require(type(event.get("schemaVersion")) is int and event["schemaVersion"] == 2
                and event["runId"] == key and event["mode"] == "spring-fixture"
                and event["actor"] == "SPRING" and event["agentCases"] == [] and event["reason"]
                and event["result"] == "PASS" and event["eventId"] and event["eventId"] not in seen
                and event["at"] and case not in results
                and expected and all(v is not None and json.dumps(actual.get(k)) == json.dumps(v)
                                     for k, v in expected.items()), f"사건 누락·중복 또는 관측 불일치 {case}")
        seen.add(event["eventId"])
        if case[0] == "S08":
            required = AUTO_MAIL_CASES[case[1]]
            require(all(json.dumps(expected.get(k)) == json.dumps(v) for k, v in required.items()),
                    f"자동 보완 메일 필수 관측 누락 {case}")
        results[case] = {k: v for k, v in event.items() if k not in ("at", "runId", "eventId")}
    require(set(results) == {(s, v) for s, variants in REQUIRED.items() for v in variants}, "19개 필수 사건 불일치")
    return results


def test_results(task, required):
    suites = set()
    count = 0
    for file in (BUILD / "test-results" / task).glob("TEST-*.xml"):
        suite = ET.parse(file).getroot()
        require(not any(int(suite.get(k, "0")) for k in ("skipped", "errors", "failures")),
                f"건너뜀 또는 실패 발생 {file.name}")
        tests = int(suite.get("tests", "0"))
        cases = suite.findall("testcase")
        require(tests == len(cases) and not any(c.find(tag) is not None for c in cases
                for tag in ("skipped", "failure", "error")),
                f"테스트 상세 불일치 {file.name}")
        if tests:
            name = suite.get("name").split(".")[-1]
            methods = {c.get("name", "").split("(")[0] for c in cases}
            missing = CRITICAL_TESTS.get(name, set()) - methods
            require(not missing, f"필수 테스트 누락 {name} {sorted(missing)}")
            suites.add(name)
            count += tests
    require(required <= suites, f"실행하지 않은 테스트 {sorted(required - suites)}")
    return count


def docker(env, *args):
    result = subprocess.run(["docker", *args], env=env, check=True, stdout=subprocess.PIPE, text=True)
    return result.stdout.strip()


@contextmanager
def disposable(env, image, port, **variables):
    flags = [arg for name in variables for arg in ("-e", name)]
    identity = docker({**env, **variables}, "run", "--rm", "-d", "-p", f"127.0.0.1::{port}", *flags, image)
    require(re.fullmatch("[0-9a-f]{64}", identity), "임시 컨테이너 ID 확인 실패")
    try:
        binding = docker(env, "port", identity, f"{port}/tcp")
        require(re.fullmatch(r"127\.0\.0\.1:[1-9]\d{0,4}", binding), "로컬 전용 포트 확인 실패")
        yield identity, binding.split(":")[-1]
    finally:
        docker(env, "rm", "-f", "-v", identity)


def regression(env, gradle):
    # These legacy suites can issue DELETE and ALTER against their configured database.
    database = "cp9_" + secrets.token_hex(8)
    password = secrets.token_hex(24)
    with disposable(env, "mysql:8.4", 3306, MYSQL_DATABASE=database, MYSQL_USER="cp9_only",
                    MYSQL_PASSWORD=password, MYSQL_RANDOM_ROOT_PASSWORD="yes") as (mysql, port), \
            disposable(env, "redis:7.4-alpine", 6379) as (redis, cache_port):
        for _ in range(90):
            probe = subprocess.run(["docker", "exec", "-e", "MYSQL_PWD", mysql, "mysql", "-h127.0.0.1",
                                    "-ucp9_only", "-BN", database, "-e", "select database()"],
                                   capture_output=True, text=True, env={**env, "MYSQL_PWD": password})
            if probe.returncode == 0 and probe.stdout.strip() == database:
                break
            time.sleep(1)
        else:
            raise RuntimeError("임시 MySQL 검증 실패. 전체 테스트를 중지합니다.")
        require(docker(env, "exec", redis, "redis-cli", "ping") == "PONG", "임시 Redis 검증 실패")
        url = f"jdbc:mysql://127.0.0.1:{port}/{database}?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true"
        gradle("test", BIDPATCH_DB_URL=url, BIDPATCH_DB_USER="cp9_only", BIDPATCH_DB_PASSWORD=password,
               SPRING_DATASOURCE_URL=url, SPRING_DATASOURCE_USERNAME="cp9_only", SPRING_DATASOURCE_PASSWORD=password,
               BIDPATCH_REDIS_HOST="127.0.0.1", BIDPATCH_REDIS_PORT=cache_port)
        return test_results("test", REGRESSION)


def verify():
    os.chdir(ROOT)
    env = {k: os.environ[k] for k in ("PATH", "HOME", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "TMPDIR",
                                     "DOCKER_HOST", "DOCKER_CONFIG", "DOCKER_CONTEXT") if k in os.environ}
    require(shutil.which("docker"), "Docker CLI가 없습니다. Docker 엔진과 JDK 21이 필요합니다.")
    endpoint = env.get("DOCKER_HOST") or docker(env, "context", "inspect", "--format", "{{.Endpoints.docker.Host}}")
    require(endpoint.startswith("unix://") and not (env.get("DOCKER_HOST") and env.get("DOCKER_CONTEXT")),
            "로컬 Docker 소켓을 지정하세요. 원격 또는 중복 설정은 사용할 수 없습니다.")
    env["DOCKER_HOST"] = endpoint
    env.pop("DOCKER_CONTEXT", None)
    docker(env, "version", "--format", "{{.Server.Version}}")
    digest = source_digest()
    with tempfile.TemporaryDirectory(prefix="cp9-a-") as tmp:
        # Keep plain ApplicationContextRunner configuration tests independent of Spring Boot overrides.
        env.update(SPRING_APPLICATION_JSON='{"bidpatch":{"scheduling":{"enabled":false},"mail":{"enabled":false}}}',
                   SPRING_CONFIG_LOCATION="classpath:/application.properties",
                   BIDPATCH_STORAGE_ROOT=tmp, MAIL_PREVIEW_DIR=tmp, BIDPATCH_DB_URL="jdbc:mysql://127.0.0.1:1/unconfigured")

        def gradle(*tasks, **overrides):
            subprocess.run(["./gradlew", "--no-daemon", "--no-configuration-cache", "--no-build-cache",
                            "--rerun-tasks", *tasks], env={**env, **overrides}, check=True)

        def replay():
            existing = set(REPLAYS.glob("*"))
            gradle("cp9Replay")
            folders = set(REPLAYS.glob("*")) - existing
            require(len(folders) == 1, "새 Spring 실행을 구분할 수 없습니다.")
            folder = folders.pop()
            return folder.name, test_results("cp9Replay", SUITES | {"Cp9ReplayTest"}), report(folder)

        gradle("testClasses", "bootJar")
        first, tests1, events1 = replay()
        total = regression(env, gradle)
        second, tests2, events2 = replay()
        require(first != second and tests1 == tests2 and events1 == events2, "독립 실행 결과 불일치")
        require(source_digest() == digest, "검증 중 소스가 변경되었습니다.")
    dest = BUILD / "reports/cp9-a" / str(uuid.uuid4())
    dest.mkdir(parents=True)
    result = dict(sourceSha256=digest, mode="spring-fixture", replayRuns=[first, second],
                  eventsPerRun=19, testsPerReplay=tests1, regressionTests=total, result="PASS")
    (dest / "summary.json").write_text(json.dumps(result, indent=2) + "\n")
    print("CP9-A VERIFIED", dest / "summary.json")


if __name__ == "__main__":
    try:
        verify()
    except (RuntimeError, OSError, KeyError, ValueError, ET.ParseError, subprocess.CalledProcessError) as error:
        sys.exit(f"CP9-A INCOMPLETE · {error}")
