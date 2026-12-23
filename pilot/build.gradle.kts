// The app the Spring Boot starter is developed and tried in.
plugins {
  java
  id("org.springframework.boot")
}

val generated = layout.buildDirectory.dir("generated/atscript")

val generateModels by tasks.registering(Exec::class) {
  inputs.dir("src/main/atscript")
  inputs.dir("../packages/java/src")
  inputs.dir("../packages/java/models")
  inputs.files("atscript.config.mjs", "../pnpm-lock.yaml")
  outputs.dir(generated)
  val out = generated.get().asFile
  commandLine(
      "node", "../packages/java/src/cli.ts",
      "--package", "dev.atscript.pilot.models",
      "--out", "$out/java",
      "--resources", "$out/resources")
}

sourceSets.main {
  java.srcDir(files(generated.map { it.dir("java") }).builtBy(generateModels))
  resources.srcDir(files(generated.map { it.dir("resources") }).builtBy(generateModels))
}

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation(project(":atscript-spring-boot-starter"))
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  // (describes the API at /v3/api-docs, and shows it at /swagger-ui.html)
  implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.3.0")
  testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
}

// (apart from the other tests: with Spring Security there, every request needs a user)
testing.suites.register<JvmTestSuite>("securityTest") {
  useJUnitJupiter("6.1.0")
  dependencies {
    implementation(project())
    implementation(project(":atscript-spring-boot-starter"))
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    implementation("org.springframework.boot:spring-boot-starter-security-test")
  }
}

tasks.check { dependsOn("securityTest") }
