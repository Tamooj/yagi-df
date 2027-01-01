// DEVELOPMENT ONLY: streams readings and log lines from the app to a listener on the desktop (see README.md).
// Self-contained so it can be dropped from release builds, or moved to its own repository, without touching core.
plugins {
    kotlin("jvm") version "2.2.20"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":core"))      // only for the JSON writer and the demo's simulator
    testImplementation(kotlin("test"))
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// gradlew :devlog:devLogDemo -PdevHost=192.168.1.50 [-PdevPort=9777]
tasks.register<JavaExec>("devLogDemo") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("devlog.DevLogDemoKt")
    args = listOf(
        (project.findProperty("devHost") as String?) ?: "127.0.0.1",
        (project.findProperty("devPort") as String?) ?: "9777",
    )
}
