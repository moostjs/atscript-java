plugins { `java-library` }

description = "Spring Boot starter: users sign in with the forms of @aooth/auth-moost, and stay signed in."

dependencies {
  // (Maven Central takes no dependency without a version, and this one is of Spring Boot)
  api(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  api(project(":atscript-spring-boot-starter"))
  api(project(":atscript-workflow-spring-boot-starter"))
  api(project(":atscript-auth"))
  api("org.springframework.boot:spring-boot-starter-security")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test {
  inputs.dir("../conformance/golden/accounts")
  inputs.dir("../conformance/golden/signin")
  providers.gradleProperty("signin.dir").orNull?.let { systemProperty("signin.dir", it) }
}
