plugins { `java-library` }

description = "Spring Boot starter: serves Atscript tables to their clients."

dependencies {
  api(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  api(project(":atscript-runtime"))
  api(project(":atscript-db"))
  implementation(project(":atscript-query"))
  api("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework:spring-tx")
  // (an app with a database has it: spring-boot-starter-jdbc, or that of JPA)
  compileOnly("org.springframework:spring-jdbc")
  // (or spring-boot-starter-mongodb)
  compileOnly("org.springframework.boot:spring-boot-mongodb")
  compileOnly("org.mongodb:mongodb-driver-sync")
  // (an app that describes its API has it: springdoc-openapi-starter-webmvc-ui, or -api)
  compileOnly("org.springdoc:springdoc-openapi-starter-webmvc-api:3.3.0")
  compileOnly("org.springframework.security:spring-security-core")
  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.springframework.boot:spring-boot-starter-mongodb")
  testImplementation("org.springdoc:springdoc-openapi-starter-webmvc-api:3.3.0")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test {
  inputs.dir("../conformance/golden/presets")
  inputs.dir("../conformance/golden/owners")
  // (others that conformance/presets.ts recorded)
  providers.gradleProperty("presets.dir").orNull?.let { systemProperty("presets.dir", it) }
  // (conformance/live.ts gives one)
  providers.environmentVariable("LIVE_DATABASE").orNull?.let { systemProperty("database.kind", it.substringBefore("//")) }
}
