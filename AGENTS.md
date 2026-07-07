# AGENTS.md

Behavioral guidelines to reduce common LLM coding mistakes. Merge with project-specific instructions as needed.

**Tradeoff:** These guidelines bias toward caution over speed. For trivial tasks, use judgment.

## 1. Think Before Coding

**Don't assume. Don't hide confusion. Surface tradeoffs.**

Before implementing:
- State your assumptions explicitly. If uncertain, ask.
- If multiple interpretations exist, present them - don't pick silently.
- If a simpler approach exists, say so. Push back when warranted.
- If something is unclear, stop. Name what's confusing. Ask.

## 2. Simplicity First

**Minimum code that solves the problem. Nothing speculative.**

- No features beyond what was asked.
- No abstractions for single-use code.
- No "flexibility" or "configurability" that wasn't requested.
- No error handling for impossible scenarios.
- If you write 200 lines and it could be 50, rewrite it.

Ask yourself: "Would a senior engineer say this is overcomplicated?" If yes, simplify.

## 3. Surgical Changes

**Touch only what you must. Clean up only your own mess.**

When editing existing code:
- Don't "improve" adjacent code, comments, or formatting.
- Don't refactor things that aren't broken.
- Match existing style, even if you'd do it differently.
- If you notice unrelated dead code, mention it - don't delete it.

When your changes create orphans:
- Remove imports/variables/functions that YOUR changes made unused.
- Don't remove pre-existing dead code unless asked.

The test: Every changed line should trace directly to the user's request.

## 4. Goal-Driven Execution

**Define success criteria. Loop until verified.**

Transform tasks into verifiable goals:
- "Add validation" -> "Write tests for invalid inputs, then make them pass"
- "Fix the bug" -> "Write a test that reproduces it, then make it pass"
- "Refactor X" -> "Ensure tests pass before and after"

For multi-step tasks, state a brief plan:
```
1. [Step] -> verify: [check]
2. [Step] -> verify: [check]
3. [Step] -> verify: [check]
```

Strong success criteria let you loop independently. Weak criteria ("make it work") require constant clarification.

---

**These guidelines are working if:** fewer unnecessary changes in diffs, fewer rewrites due to overcomplication, and clarifying questions come before implementation rather than after mistakes.

## 项目说明：kt-rss

`kt-rss` 是一个用 Kotlin/Spring Boot 重构的 Web RSS/feed 阅读器后端，派生自 `yarr`。它服务现有 Web UI，使用 SQLite 存储订阅源、文章、设置和认证数据，并保留兼容的 yarr HTTP API、Fever API、Google Reader 风格 API、OPML 导入导出、定时刷新和辅助 CLI 命令。

### 技术栈与依赖

- Gradle 项目名：`kt-rss`
- Kotlin 版本：`2.4.0`
- Spring Boot 版本：`4.1.0`
- Java/GraalVM：JDK 25
- 构建系统：Gradle Kotlin DSL
- 主要依赖：Spring Web MVC、Spring Data JPA、SQLite JDBC、Hibernate SQLite dialect、Jackson JSON/XML、ROME、jsoup、GraalVM Native Build Tools。

### 常用命令

- 运行完整测试：`JAVA_HOME="$HOME/.local/share/mise/installs/java/graalvm-community-25.0.2/Contents/Home" ./gradlew test`
- 构建 JVM jar：`JAVA_HOME="$HOME/.local/share/mise/installs/java/graalvm-community-25.0.2/Contents/Home" ./gradlew bootJar`
- 构建 GraalVM Native Image：`JAVA_HOME="$HOME/.local/share/mise/installs/java/graalvm-community-25.0.2/Contents/Home" ./gradlew nativeCompile`

Native 可执行文件输出到 `build/native/nativeCompile/kt-rss`。默认配置位于 `src/main/resources/application.yaml`，命令行 flags 与 `YARR_*` 环境变量保留用于兼容迁移。

### 目录结构

- `src/main/kotlin/yarr`：Spring Boot 应用入口。
- `src/main/kotlin/yarr/configuration`：flags、环境变量、auth filter、SQLite datasource 和 server 配置。
- `src/main/kotlin/yarr/controller`：Web、API、Fever、Google Reader、OPML、generated RSS 和 page fetching controllers。
- `src/main/kotlin/yarr/mapper`：Spring Data JPA repositories 与 SQLite 持久化 facade。
- `src/main/kotlin/yarr/service`：feed refresh、backup、Bilibili generated RSS、readability。
- `src/main/kotlin/yarr/parser`：RSS、Atom、RDF 和 JSON Feed 解析。
- `src/main/kotlin/yarr/opml`：OPML 解析与导出模型。
- `src/main/kotlin/yarr/util`：HTTP、auth、HTML sanitizer、CSS selector、CLI helper。
- `src/assets`：Web UI 静态资源，作为 Spring resources 打包。
- `src/test`：Kotlin/JUnit 5 测试。
- `doc`：构建说明、API 说明、格式说明、changelog。
- `etc`：图标和示例配置文件。

### 编码与验证

- 修改应尽量限制在相关 package 内；除非目标行为需要，否则避免跨 package 重写。
- 涉及 parser、mapper/storage、controller、sanitizer、OPML、URL/content 行为时，在相邻 package 中新增或更新聚焦测试。
- 最终验证优先使用 `./gradlew test`。影响 native image、resource hints 或启动路径时再运行 `./gradlew nativeCompile` 并做简单 smoke test。
- 不要提交生成的二进制文件、本地数据库、`build/`、`.gradle/`、`.idea/` 或其他本地 artifact。

## Agent skills

### Issue tracker

Issues and PRDs for this repo are tracked in GitHub Issues for `lizhian/kt-rss`. See `docs/agents/issue-tracker.md`.

### Triage labels

Use the default five-label triage vocabulary. See `docs/agents/triage-labels.md`.

### Domain docs

This repo uses a single-context domain documentation layout. See `docs/agents/domain.md`.
