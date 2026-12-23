plugins {
  java
  id("org.springframework.boot") version "4.2.1"
  id("dev.atscript") version "0.1.0"
}

java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }

repositories { mavenCentral() }

atscript { packageName = "com.example.shop.models" }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation("dev.atscript:atscript-spring-boot-starter:0.1.0")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  runtimeOnly("org.xerial:sqlite-jdbc:3.55.0.0")
}
