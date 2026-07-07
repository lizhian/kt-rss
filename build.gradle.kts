plugins {
    kotlin("jvm") version "2.4.0"
    kotlin("plugin.spring") version "2.4.0"
    kotlin("plugin.jpa") version "2.4.0"
    id("org.springframework.boot") version "4.1.0"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.graalvm.buildtools.native") version "1.1.3"
}

group = "io.github.lizhian"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-xml")
    implementation("com.rometools:rome:2.1.0")
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("org.hibernate.orm:hibernate-community-dialects")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
}

sourceSets {
    main {
        resources {
            srcDir("src/assets")
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

graalvmNative {
    metadataRepository {
        enabled.set(true)
    }

    binaries {
        named("main") {
            imageName.set("kt-rss")
            mainClass.set("yarr.YarrApplicationKt")
            classpath(
                files(
                    layout.buildDirectory.dir("classes/java/aot"),
                    layout.buildDirectory.dir("generated/aotClasses"),
                    layout.buildDirectory.dir("resources/aot"),
                ),
            )
            buildArgs.add("--no-fallback")
            buildArgs.add("-H:ConfigurationFileDirectories=${layout.buildDirectory.get().asFile}/resources/aot/META-INF/native-image/io.github.lizhian/kt-rss")
        }
    }
}
