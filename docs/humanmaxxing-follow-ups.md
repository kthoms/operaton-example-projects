# HumanMaxxing follow-ups

Proposals from the agent onboarding, in the order to do them (the first is the next one). None is filed as an issue and none is switched on: each waits for your approval. A finished item is deleted from this file.

## Make Testcontainers work with Colima on this machine

- **Change (per machine, not in the repository):** `export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`, or `docker.socket.override` / `testcontainers.docker.socket.override` in `~/.testcontainers.properties`.
- **Evidence:** tried once, `./mvnw -B -ntp verify` in `examples/operaton-flowset-sso`: the unit test passes, `LoanPlatformIT` fails only because Ryuk cannot mount the Colima socket (`~/.colima` is a symlink to the external SSD; daemon error "mkdir …/.colima: file exists").
- **Needs first:** nothing. Then try the check again.

## Install JDK 21

- **Change:** install Temurin 21 (for example `brew install --cask temurin@21`), or enable Gradle toolchain auto-provisioning (foojay plugin).
- **Evidence:** tried once, `./gradlew build --no-daemon` fails only because no Java 21 toolchain is installed (Temurin 17 and 25 are); the build pins `languageVersion=21` (`examples/operaton-flowset-sso/build.gradle.kts:10`).
- **Needs first:** nothing.

## Secret scan with an allowlist

- **Change:** confirm the hits are throwaway dev values, add a `.gitleaks.toml` allowlist for them, then fill checkpoint's and ship's `SECRET_SCAN_CMD` with checkpoint's worked default (and its `allowed-tools`).
- **Evidence:** tried once with gitleaks 8.30.1: 2 hits in the tree, `examples/operaton-flowset-sso/oauth2-proxy/oauth2-proxy.cfg:19` and `examples/operaton-flowset-sso/src/test/java/org/operaton/examples/flowsetsso/LoanPlatformIT.java:51`; 2 more in history under the old path `examples/loan-platform-sso/` (`docker-compose.yml:36`, `docs/arc42/07-deployment-view.md:52`). The standards allow throwaway dev credentials (`docs/EXAMPLE_STANDARDS.md:98`).
- **Needs first:** your confirmation that all four are dev values.

## Live check of the guards

- **Change:** in the first Claude Code session started in the repository's top folder after the merge, run `/hooks` (the four handlers are listed) and edit one protected file (a `warn-only:` line appears).
- **Evidence:** `bash .claude/hooks/hooks-check.sh` passed offline (`HOOKS-RESULT hooks-check PASS verified hooks=4`); the onboarding session itself is not guarded.
- **Needs first:** the merge, and a new session.

## Turn on Gradle builds in CI

- **Change:** fill `gradle_whitelist` in `.github/workflows/ci.yml:57` (or drop the filter) so every changed example also runs `./gradlew build` (a protected file).
- **Evidence:** `docs/EXAMPLE_STANDARDS.md:140` requires both wrappers in CI; the whitelist is `'[]'`, so the `build-gradle` job never runs.
- **Needs first:** nothing.

## Add the existing example to the root README catalog

- **Change:** replace "*(first project coming soon)*" (`README.md:35`) with a row for `operaton-flowset-sso` (a protected file).
- **Evidence:** the example exists under `examples/operaton-flowset-sso`.
- **Needs first:** nothing.

## Decide where plans live

- **Change:** either remove `docs/superpowers/plans` from `.gitignore:23`, or point `AGENTS.md:39` and the skills' plan folders (start, review-plan, review-code `PLAN_DIR`, checkpoint `PLAN_ARCHIVE_DIR`, ship `PLANS_DIR`) at a tracked folder.
- **Evidence:** the folder is ignored, yet `AGENTS.md:39` sends agents there and `docs/superpowers/plans/2026-06-19-repository-setup.md` is tracked anyway; plans written by the skills would never be committed.
- **Needs first:** your choice.

## Protect more files

- **Change:** add to `.claude/protected-files.txt`: `examples/*/.mvn/wrapper/maven-wrapper.properties`, `examples/*/gradle/wrapper/gradle-wrapper.properties`, `.github/workflows/auto-merge.yml`, `.github/auto-merge.config.yml`.
- **Evidence:** wrapper versions are pinned repo-wide (`README.md:18-19`, `AGENTS.md:50-51`); the auto-merge workflow has `contents: write` and approves and squash-merges PRs from its config (`.github/workflows/auto-merge.yml:13-15`, `:32-33`).
- **Needs first:** nothing.

## Keep agent configuration in the review fingerprint

- **Change:** in `.claude/skills/ship/ship.env` set `DOCS_KEEP_BOUND=^(\.claude/|CLAUDE\.md$|AGENTS\.md$|docs/EXAMPLE_STANDARDS\.md$|README\.md$)`.
- **Evidence:** `DOCS_ALLOWLIST` excludes every `.md`/`.txt`, so an edit to the protected list, the critical paths, `CLAUDE.md`, `AGENTS.md`, the standards or the version table after a review does not invalidate it.
- **Needs first:** nothing.

## Add the Camunda check as an invariant check

- **Change:** in checkpoint's values set `INVARIANT_CMDS=! git grep -q -i camunda -- examples` and add `Bash(! git grep -q -i camunda -- examples)` to its `allowed-tools`.
- **Evidence:** tried once: clean. Rule: `AGENTS.md:16-20`. Ready to switch on.
- **Needs first:** nothing.

## Branch protection on main

- **Change:** protect `main` and require the CI jobs, if pull requests should be the way into `main`; then set `REQUIRED_CHECKS_CMD` in `ship.env`.
- **Evidence:** `gh api repos/kthoms/operaton-example-projects/branches/main/protection` answers "Branch not protected"; the standards say a red project blocks merge (`docs/EXAMPLE_STANDARDS.md:140-141`). At onboarding you chose to plan around the repository as it is.
- **Needs first:** your decision on the pull-request flow.

## Lint the shell scripts

- **Change:** install `shellcheck` and fill checkpoint's `LINT_CMD` / ship's `LINT_CI_CMD` with `shellcheck scripts/*.sh examples/*/keycloak/*.sh examples/*/nginx/*.sh`.
- **Evidence:** 3 shell scripts; `shellcheck` is not installed. No other linter is configured (no type-check command either: javac runs inside the build).
- **Needs first:** `brew install shellcheck`.

## Bind ship's checks

- **Change:** once the builds pass on this machine, set `CHECK_TASKS=test:both,build:both,secrets:both` with `CHECK_CMD_test`, `CHECK_CMD_build`, `CHECK_CMD_secrets` in `ship.env`, and fill checkpoint's `TEST_CMD` / `BUILD_CMD` and ship's quality-gate slots (adding each command to the skills' `allowed-tools`).
- **Evidence:** all check slots are empty since the install; see the first three items for each check's result.
- **Needs first:** the Colima, JDK 21 and secret-scan items.

## Read GitHub project boards

- **Change:** `gh auth refresh -s read:project`, then check whether a board exists for this repository.
- **Evidence:** `gh project list` failed: the token lacks `read:project`.
- **Needs first:** your sign-in.

## Confirm the production and cloud rules in CLAUDE.md

- **Change:** confirm with the team, or trim, the template rules about production data, Terraform/IaC, row-level security and cloud credentials (`CLAUDE.md` "#2 RULE", "Infrastructure Permission Model", Tool Discipline's cloud-credentials line).
- **Evidence:** nothing in this repository deploys today; they were kept because the planned OpenShift example brings deployments.
- **Needs first:** nothing.

## Second opinion from another vendor

- **Change:** fill `SECOND_OPINION_CMD` in review-code and review-plan with the `second-opinion` plugin's command. **This sends your diffs, plans and requirements to that vendor.** The plugin (trailofbits) is enabled for the project since the onboarding; confirm that with the team.
- **Evidence:** the plugin's command was not checked in this session.
- **Needs first:** your consent to sending code to that vendor, and the plugin answering in a session.

## Turn on the end-to-end gate for the gateway and SSO paths

- **Change:** `sed -i.bak 's/^# off: //' .claude/critical-paths.txt && rm .claude/critical-paths.txt.bak` (a protected file: the guard asks), then remove the "Not switched on yet" line under the Test Thoroughness Gate in `CLAUDE.md`.
- **Evidence:** confirmed critical paths `examples/*/nginx/**`, `examples/*/oauth2-proxy/**`, `examples/*/keycloak/**` are all `# off:`.
- **Needs first:** the ITs passing on this machine.

## Switch the guards on

- **Change:** the protected-file guard, the commit check and the review nudge have only warned since the install. Switch them on: the guard asks before a change to a protected file, the commit check refuses a commit while `! git grep -q -i camunda -- examples` fails, and the review nudge holds a stop once when a change has no review. Run `bash ~/humanmaxxing/hooks/bin/hooks-install.sh plan --hooks protected-file-guard,commit-check,pending-question-reprint,review-nudge --settings .claude/settings.json --mode enforce`, review it, then the same command with `apply … --approved <hash>`.
- **Evidence:** none yet: the first guarded session is the first one after the merge.
- **Needs first:** the live check, and the commit check passing on `main`.
