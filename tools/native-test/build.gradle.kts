plugins {
    kotlin("jvm") version "1.9.24"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(kotlin("stdlib"))
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.json:json:20240303")
}

sourceSets {
    main {
        kotlin {
            srcDir("../../modules/portal-hotspot/android/src/main/java")
            srcDir("../../tests/native")
            srcDir("src")
            include("**/GuestServer.kt")
            include("**/GuestProxyServer.kt")
            include("**/GuestServerTest.kt")
            include("**/GuestServerExtraTest.kt")
        }
    }
}

tasks.register<JavaExec>("guestTest") {
    group = "verification"
    description = "Runs the real GuestServer contract test (tests/native/GuestServerTest.kt)"
    mainClass.set("expo.modules.portalhotspot.GuestServerTestKt")
    classpath = sourceSets["main"].output + configurations.getByName("runtimeClasspath")
}

tasks.register<JavaExec>("guestExtraTest") {
    group = "verification"
    description = "Runs extended integrity tests for GuestServer"
    mainClass.set("expo.modules.portalhotspot.GuestServerExtraTestKt")
    classpath = sourceSets["main"].output + configurations.getByName("runtimeClasspath")
}

tasks.register("verifyAll") {
    dependsOn("guestTest", "guestExtraTest")
}
