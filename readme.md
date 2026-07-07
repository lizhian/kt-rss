# kt-rss

`kt-rss` is a Kotlin/Spring Boot RSS/feed reader backend derived from yarr.

It serves the existing web reader UI, stores reader data in SQLite, exposes the yarr HTTP APIs, supports RSS/Atom/RDF/JSON Feed parsing, OPML import/export, Fever API compatibility, Google Reader style API compatibility, scheduled feed refresh, backups, and generated Bilibili ranking RSS feeds.

## Stack

- Kotlin 2.4
- Spring Boot 4.1
- Gradle Kotlin DSL
- Spring Web MVC
- Spring Data JPA with SQLite
- Jackson JSON/XML
- ROME RSS/Atom helpers
- jsoup
- GraalVM Native Image

## Build

Use GraalVM JDK 25.

```bash
./gradlew test
./gradlew nativeCompile
```

The native executable is written to:

```text
build/native/nativeCompile/kt-rss
```

## Run

```bash
./build/native/nativeCompile/kt-rss
```

Runtime defaults are in `src/main/resources/application.yaml`.
Command line flags and `YARR_*` environment variables can still override common settings such as address, base path, database path, TLS files, and log file.

Common flags:

```text
-addr 127.0.0.1:7070
-base /reader
-db storage.db
-cert-file /path/cert.pem
-key-file /path/key.pem
-log-file /path/kt-rss.log
-open
-version
```

## CLI Helpers

The native binary also keeps the migrated helper commands:

```bash
./build/native/nativeCompile/kt-rss feed2json <url-or-file>
./build/native/nativeCompile/kt-rss readability <url-or-file>
```

## Credits

This project is derived from [nkanaev/yarr](https://github.com/nkanaev/yarr).
The web UI icons are from [Feather](https://feathericons.com/).
