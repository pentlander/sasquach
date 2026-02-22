plugins {
    java
    id("application")
    // Needed for classindex
    id("org.gradlex.extra-java-module-info") version "1.13.1"
}

group = "com.pentlander"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

extraJavaModuleInfo {
    failOnMissingModuleInfo.set(false)
    automaticModule("org.atteo.classindex:classindex", "classindex")
}

java {
    modularity.inferModulePath.set(true)
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(22))
    }
}

dependencies {
    annotationProcessor("io.soabase.record-builder:record-builder-processor:37")
    annotationProcessor("org.atteo.classindex:classindex:3.13")

    compileOnly("io.soabase.record-builder:record-builder-core:37")

    implementation("org.atteo.classindex:classindex:3.13")
    implementation("info.picocli:picocli:4.7.6")
    implementation("org.jspecify:jspecify:1.0.0")

    testImplementation("org.junit.jupiter:junit-jupiter-api:5.9.0")
    testImplementation("org.junit.jupiter:junit-jupiter-params")
    testImplementation("org.assertj:assertj-core:3.23.1")
    testImplementation("org.mockito:mockito-core:4.8.0")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("--enable-preview")
}

tasks.withType<JavaExec>().configureEach {
    jvmArgs("--enable-preview")
}

tasks.getByName<Test>("test") {
    useJUnitPlatform()
    jvmArgs("--enable-preview")
    systemProperty("junit.jupiter.execution.parallel.enabled", true)
    systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "same_thread")
}
