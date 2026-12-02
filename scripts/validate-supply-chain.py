#!/usr/bin/env python3

"""Validate immutable build inputs that remain part of the release path."""

import json
import pathlib
import re
import shlex
import sys


ROOT = pathlib.Path(__file__).resolve().parent.parent
SHA256 = re.compile(r"^[0-9a-f]{64}$")
ACTION_SHA = re.compile(r"^[^@\s]+@[0-9a-f]{40}$")
IMAGE_TAG = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$")
IMAGE_REPOSITORY = re.compile(
    r"^[a-z0-9]+(?:[._-][a-z0-9]+)*(?::[0-9]+)?"
    r"(?:/[a-z0-9]+(?:(?:[._]|__|[-]+)[a-z0-9]+)*)*$"
)
LOCAL_CI_IMAGES = {"portfolio-api:ci", "portfolio-web:ci"}

DOCKER_RUN_FLAG_OPTIONS = {
    "--detach",
    "--init",
    "--interactive",
    "--oom-kill-disable",
    "--privileged",
    "--publish-all",
    "--quiet",
    "--read-only",
    "--rm",
    "--sig-proxy",
    "--tty",
}
DOCKER_RUN_VALUE_OPTIONS = {
    "--add-host",
    "--annotation",
    "--attach",
    "--blkio-weight",
    "--blkio-weight-device",
    "--cap-add",
    "--cap-drop",
    "--cgroup-parent",
    "--cgroupns",
    "--cidfile",
    "--cpu-period",
    "--cpu-quota",
    "--cpu-rt-period",
    "--cpu-rt-runtime",
    "--cpu-shares",
    "--cpus",
    "--cpuset-cpus",
    "--cpuset-mems",
    "--detach-keys",
    "--device",
    "--device-cgroup-rule",
    "--device-read-bps",
    "--device-read-iops",
    "--device-write-bps",
    "--device-write-iops",
    "--dns",
    "--dns-option",
    "--dns-search",
    "--domainname",
    "--entrypoint",
    "--env",
    "--env-file",
    "--expose",
    "--gpus",
    "--group-add",
    "--health-cmd",
    "--health-interval",
    "--health-retries",
    "--health-start-interval",
    "--health-start-period",
    "--health-timeout",
    "--hostname",
    "--ip",
    "--ip6",
    "--ipc",
    "--isolation",
    "--kernel-memory",
    "--label",
    "--label-file",
    "--link",
    "--link-local-ip",
    "--log-driver",
    "--log-opt",
    "--mac-address",
    "--memory",
    "--memory-reservation",
    "--memory-swap",
    "--memory-swappiness",
    "--mount",
    "--name",
    "--network",
    "--network-alias",
    "--oom-score-adj",
    "--pid",
    "--pids-limit",
    "--platform",
    "--publish",
    "--pull",
    "--restart",
    "--runtime",
    "--security-opt",
    "--shm-size",
    "--stop-signal",
    "--stop-timeout",
    "--storage-opt",
    "--sysctl",
    "--tmpfs",
    "--ulimit",
    "--user",
    "--userns",
    "--uts",
    "--volume",
    "--volume-driver",
    "--volumes-from",
    "--workdir",
}
DOCKER_RUN_SHORT_FLAG_OPTIONS = set("diPqt")
DOCKER_RUN_SHORT_VALUE_OPTIONS = set("acehlmpuvw")


def fail(message: str) -> None:
    print(f"supply-chain validation failed: {message}", file=sys.stderr)
    raise SystemExit(1)


def require_file(relative_path: str) -> pathlib.Path:
    path = ROOT / relative_path
    if not path.is_file() or path.stat().st_size == 0:
        fail(f"missing required file: {relative_path}")
    return path


def validate_actions() -> None:
    for workflow in sorted((ROOT / ".github/workflows").glob("*.yml")):
        for line_number, line in enumerate(workflow.read_text(encoding="utf-8").splitlines(), 1):
            match = re.search(r"\buses:\s*([^\s#]+)", line)
            if not match:
                continue
            reference = match.group(1)
            if reference.startswith("./"):
                continue
            if not ACTION_SHA.fullmatch(reference):
                fail(f"{workflow.relative_to(ROOT)}:{line_number} action is not pinned to a full commit SHA: {reference}")


def workflow_shell_lines(workflow: pathlib.Path):
    """Yield shell lines after joining explicit backslash continuations."""
    buffered = ""
    start_line = 0
    for line_number, line in enumerate(workflow.read_text(encoding="utf-8").splitlines(), 1):
        if not buffered:
            start_line = line_number
        buffered = f"{buffered} {line.lstrip()}" if buffered else line
        if buffered.rstrip().endswith("\\"):
            buffered = buffered.rstrip()[:-1]
            continue
        yield start_line, buffered
        buffered = ""
    if buffered:
        yield start_line, buffered


def docker_run_image(tokens: list[str], start: int, location: str) -> str:
    index = start
    while index < len(tokens):
        token = tokens[index]
        if token == "--":
            index += 1
            break
        if not token.startswith("-") or token == "-":
            break

        if token.startswith("--"):
            option, separator, _ = token.partition("=")
            if option in DOCKER_RUN_FLAG_OPTIONS:
                index += 1
                continue
            if option in DOCKER_RUN_VALUE_OPTIONS:
                if separator:
                    index += 1
                elif index + 1 < len(tokens):
                    index += 2
                else:
                    fail(f"{location} docker run option has no value: {option}")
                continue
            fail(f"{location} unsupported docker run option prevents image validation: {option}")

        short_options = token[1:]
        position = 0
        while position < len(short_options):
            option = short_options[position]
            if option in DOCKER_RUN_SHORT_FLAG_OPTIONS:
                position += 1
                continue
            if option in DOCKER_RUN_SHORT_VALUE_OPTIONS:
                if position + 1 == len(short_options):
                    if index + 1 >= len(tokens):
                        fail(f"{location} docker run option has no value: -{option}")
                    index += 1
                position = len(short_options)
                continue
            fail(f"{location} unsupported docker run option prevents image validation: -{option}")
        index += 1

    if index >= len(tokens) or tokens[index] in {"&&", "||", ";", "|"}:
        fail(f"{location} docker run command has no image reference")
    return tokens[index].strip("'\"")


def validate_helper_image(image: str, location: str, command_tokens: list[str]) -> None:
    if image in LOCAL_CI_IMAGES:
        pull_disabled = "--pull=never" in command_tokens or any(
            command_tokens[index:index + 2] == ["--pull", "never"]
            for index in range(len(command_tokens) - 1)
        )
        if not pull_disabled:
            fail(f"{location} locally built image must disable registry pulls: {image}")
        return

    reference, separator, digest = image.partition("@sha256:")
    repository_tag, tag_separator, tag = reference.rpartition(":")
    if (
        separator != "@sha256:"
        or not SHA256.fullmatch(digest)
        or tag_separator != ":"
        or not IMAGE_TAG.fullmatch(tag)
        or not IMAGE_REPOSITORY.fullmatch(repository_tag)
    ):
        fail(f"{location} docker run image must have an explicit tag and sha256 digest: {image}")


def validate_workflow_helper_images() -> None:
    workflows = sorted((ROOT / ".github/workflows").glob("*.yml"))
    workflows.extend(sorted((ROOT / ".github/workflows").glob("*.yaml")))
    for workflow in workflows:
        for line_number, line in workflow_shell_lines(workflow):
            lexer = shlex.shlex(line, posix=False)
            lexer.whitespace_split = True
            lexer.commenters = ""
            try:
                tokens = list(lexer)
            except ValueError as error:
                if re.search(r"\bdocker\s+run\b", line):
                    fail(f"{workflow.relative_to(ROOT)}:{line_number} cannot parse docker run command: {error}")
                continue
            for index in range(len(tokens) - 1):
                if pathlib.PurePath(tokens[index]).name != "docker" or tokens[index + 1] != "run":
                    continue
                location = f"{workflow.relative_to(ROOT)}:{line_number}"
                image = docker_run_image(tokens, index + 2, location)
                validate_helper_image(image, location, tokens[index + 2:])


def validate_dockerfiles() -> None:
    for relative_path in ("apps/api/Dockerfile", "apps/web/Dockerfile"):
        dockerfile = require_file(relative_path)
        for line_number, line in enumerate(dockerfile.read_text(encoding="utf-8").splitlines(), 1):
            if not line.startswith("FROM "):
                continue
            image = line.split()[1]
            if not re.search(r"@sha256:[0-9a-f]{64}$", image):
                fail(f"{relative_path}:{line_number} base image is not digest pinned: {image}")


def validate_gradle() -> None:
    java_version = require_file(".java-version").read_text(encoding="utf-8").strip()
    if not re.fullmatch(r"\d+\.\d+\.\d+", java_version):
        fail(".java-version must pin an exact JDK feature release")
    properties = require_file("apps/api/gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
    match = re.search(r"^distributionSha256Sum=([^\s]+)$", properties, re.MULTILINE)
    if not match or not SHA256.fullmatch(match.group(1)):
        fail("Gradle wrapper distributionSha256Sum is missing or malformed")
    distribution_match = re.search(r"gradle-(\d+\.\d+(?:\.\d+)?)-bin\.zip", properties)
    if not distribution_match:
        fail("Gradle wrapper distribution URL is missing or malformed")
    api_dockerfile = require_file("apps/api/Dockerfile").read_text(encoding="utf-8")
    java_major = java_version.split(".", 1)[0]
    if not re.search(
        rf"^FROM eclipse-temurin:{re.escape(java_major)}\.[^\s@]+-jdk-noble@sha256:[0-9a-f]{{64}} AS build$",
        api_dockerfile,
        re.MULTILINE,
    ):
        fail("apps/api/Dockerfile build JDK major must match the repository toolchain")
    if "./gradlew --no-daemon installDist" not in api_dockerfile:
        fail("apps/api/Dockerfile must build with the repository Gradle wrapper")
    if not re.search(
        rf"^FROM eclipse-temurin:{re.escape(java_major)}\.[^\s@]+-jre-noble@sha256:[0-9a-f]{{64}}$",
        api_dockerfile,
        re.MULTILINE,
    ):
        fail("apps/api/Dockerfile runtime JRE major must match the repository toolchain")
    if not re.search(
        r'^\s*CMD \["/app/bin/healthcheck"\]$',
        api_dockerfile,
        re.MULTILINE,
    ):
        fail("apps/api/Dockerfile must use the image-owned lightweight API health probe")
    if "RUN /usr/bin/curl --version" not in api_dockerfile:
        fail("apps/api/Dockerfile must verify the health probe's curl dependency during the build")
    if "COPY --chmod=0755 docker/healthcheck.sh /app/bin/healthcheck" not in api_dockerfile:
        fail("apps/api/Dockerfile must install the executable API health probe")
    require_file("apps/api/docker/healthcheck.sh")


def validate_compose_healthchecks() -> None:
    for compose_file in sorted(ROOT.glob("docker-compose*.yml")):
        lines = compose_file.read_text(encoding="utf-8").splitlines()
        try:
            service_start = lines.index("  portfolio-api:") + 1
        except ValueError:
            continue
        service_lines = []
        for line in lines[service_start:]:
            if re.match(r"^  [A-Za-z0-9_.-]+:\s*$", line):
                break
            service_lines.append(line)
        if any(line.startswith("    healthcheck:") for line in service_lines):
            fail(f"{compose_file.relative_to(ROOT)} must inherit the API image healthcheck")


def validate_node() -> None:
    node_version = require_file(".node-version").read_text(encoding="utf-8").strip()
    package = json.loads(require_file("apps/web/package.json").read_text(encoding="utf-8"))
    if package.get("engines", {}).get("node") != node_version:
        fail(".node-version and package.json engines.node differ")
    package_manager = package.get("packageManager", "")
    package_manager_match = re.fullmatch(r"npm@(\d+\.\d+\.\d+)(?:\+[a-z0-9-]+\.[a-f0-9]+)?", package_manager)
    if not package_manager_match:
        fail("packageManager must pin an exact npm version")
    if package.get("engines", {}).get("npm") != package_manager_match.group(1):
        fail("package.json packageManager and engines.npm differ")
    lock = json.loads(require_file("apps/web/package-lock.json").read_text(encoding="utf-8"))
    if lock.get("lockfileVersion") != 3:
        fail("package-lock.json must use lockfileVersion 3")
    lock_engines = lock.get("packages", {}).get("", {}).get("engines", {})
    if lock_engines != package.get("engines"):
        fail("package-lock.json and package.json engines differ")

    dockerfile = require_file("apps/web/Dockerfile").read_text(encoding="utf-8")
    if not re.search(rf"^FROM node:{re.escape(node_version)}-alpine@sha256:[0-9a-f]{{64}} AS build$", dockerfile, re.MULTILINE):
        fail("apps/web/Dockerfile Node image must match .node-version")
    if "node scripts/install-npm.mjs" not in dockerfile:
        fail("apps/web/Dockerfile must activate the packageManager-pinned npm")


def validate_ci_toolchains() -> None:
    toolchains = (
        ("setup-java", "java-version", ".java-version"),
        ("setup-node", "node-version", ".node-version"),
    )
    workflow_paths = (".github/workflows/ci-verify.yml", ".github/workflows/ci-build.yml")
    for workflow_path in workflow_paths:
        workflow = require_file(workflow_path).read_text(encoding="utf-8")
        for step in re.split(r"(?m)^      - ", workflow)[1:]:
            for action, version_input, version_file in toolchains:
                if f"uses: actions/{action}@" not in step:
                    continue
                if not re.search(
                    rf"^          {version_input}-file: {re.escape(version_file)}$", step, re.MULTILINE
                ) or re.search(rf"^          {version_input}:", step, re.MULTILINE):
                    fail(f"{workflow_path} {action} must read {version_file} directly")
        if "setup-node" in workflow and "node scripts/install-npm.mjs" not in workflow:
            fail(f"{workflow_path} must activate the packageManager-pinned npm")

    verify_workflow = require_file(".github/workflows/ci-verify.yml").read_text(encoding="utf-8")
    if "python3 scripts/validate-supply-chain.py" not in verify_workflow:
        fail("ci-verify.yml must run the supply-chain validator")
    for context in ("./apps/api", "./apps/web"):
        if not re.search(rf"^\s*context:\s*{re.escape(context)}\s*$", verify_workflow, re.MULTILINE):
            fail(f"ci-verify.yml must build {context} without pushing")
    if "docker/build-push-action@" not in verify_workflow or "push: false" not in verify_workflow:
        fail("ci-verify.yml must perform no-push production image builds")


def validate_required_ci() -> None:
    workflow = require_file(".github/workflows/ci-test.yml").read_text(encoding="utf-8")
    gate = re.search(r"(?ms)^  ci-required:\n(.*?)(?=^  [\w-]+:|\Z)", workflow)
    if not gate:
        fail("ci-test.yml must expose the required ci-required job")
    job = gate.group(1)
    for required_line in (
        "    needs: verify",
        "    if: ${{ always() }}",
        '        run: test "${{ needs.verify.result }}" = success',
    ):
        if required_line not in job.splitlines():
            fail("ci-required must always run and fail unless verify succeeds")
    if "continue-on-error:" in job:
        fail("ci-required must not ignore verification failures")


def validate_renovate() -> None:
    config = json.loads(require_file("renovate.json").read_text(encoding="utf-8"))
    java_major = require_file(".java-version").read_text(encoding="utf-8").strip().split(".", 1)[0]
    if config.get("extends") != ["github>krbob/renovate-config:monthly"]:
        fail("Renovate must inherit the shared monthly update policy")
    package_rules = config.get("packageRules", [])
    if any(rule.get("automerge") is False for rule in package_rules):
        fail("Renovate package rules must not disable automerge")
    java_runtime_rules = [
        rule
        for rule in package_rules
        if "dockerfile" in rule.get("matchManagers", [])
        and "eclipse-temurin" in rule.get("matchPackageNames", [])
    ]
    if not any(rule.get("allowedVersions") == f"/^{java_major}\\./" for rule in java_runtime_rules):
        fail("Renovate must keep the API runtime on the repository Java major")


def main() -> None:
    validate_actions()
    validate_workflow_helper_images()
    validate_dockerfiles()
    validate_gradle()
    validate_compose_healthchecks()
    validate_node()
    validate_ci_toolchains()
    validate_required_ci()
    validate_renovate()
    print("Supply-chain inputs verified: actions, helper and base images, and the Gradle wrapper are immutable.")


if __name__ == "__main__":
    main()
