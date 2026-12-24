// An app whose users sign in with the auth starter, for the browser test of its forms.
plugins {
  java
  id("org.springframework.boot")
  id("dev.atscript")
}

atscript {
  packageName = "dev.atscript.accounts.models"
  // (an application has it in its node_modules)
  generator = file("../packages/java/src/cli.ts")
}

tasks.generateAtscript {
  inputs.dir("../packages/java/src")
  inputs.dir("../packages/java/models")
}

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation(project(":atscript-auth-spring-boot-starter"))
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  runtimeOnly("org.xerial:sqlite-jdbc:3.55.0.0")
}
