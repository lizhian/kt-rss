## Compilation

Prerequisites:

* GraalVM JDK 25
* A C compiler supported by GraalVM Native Image

Run tests:

```bash
./gradlew test
```

Build a JVM jar:

```bash
./gradlew bootJar
```

Build the native executable:

```bash
./gradlew nativeCompile
```

The native executable is generated at:

```text
build/native/nativeCompile/kt-rss
```

## Configuration

Default runtime configuration lives in:

```text
src/main/resources/application.yaml
```

The binary still accepts the migrated yarr flags for compatibility:

```text
-addr
-base
-db
-cert-file
-key-file
-log-file
-open
-version
```

Environment variable overrides are also supported:

```text
YARR_ADDR
YARR_BASE
YARR_DB
YARR_CERTFILE
YARR_KEYFILE
YARR_LOGFILE
```
