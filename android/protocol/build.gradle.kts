import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // Certificate generation is only used by the receiver; it adds BouncyCastle itself.
    compileOnly("org.bouncycastle:bcpkix-jdk18on:1.79")
    testImplementation(kotlin("test"))
    testImplementation("org.bouncycastle:bcpkix-jdk18on:1.79")
}

tasks.test { useJUnitPlatform() }
