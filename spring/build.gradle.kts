plugins { `java-library` }

description = "Spring Boot starter: serves Atscript tables to their clients."

dependencies {
  api(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  api(project(":atscript-runtime"))
  api(project(":atscript-db"))
  api("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework:spring-tx")
  // (an app with a database has it: spring-boot-starter-jdbc, or that of JPA)
  compileOnly("org.springframework:spring-jdbc")
  compileOnly("org.springframework.security:spring-security-core")
  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
}
