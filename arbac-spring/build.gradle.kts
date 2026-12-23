plugins { `java-library` }

description = "Spring Boot starter: roles decide what requests may do with Atscript tables."

dependencies {
  api(project(":atscript-spring-boot-starter"))
  api(project(":atscript-arbac"))
  // (an app that signs its users in with something else says itself who they are)
  compileOnly("org.springframework.security:spring-security-core")
  testImplementation(testFixtures(project(":atscript-arbac")))
  testImplementation("org.springframework.security:spring-security-core")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test {
  inputs.files(
      "../conformance/golden/sqlite/arbac.json", "../conformance/golden/sqlite/tables.db",
      "../conformance/golden/sqlite/graph.json", "../conformance/golden/lists.json",
      "../conformance/golden/presets/graph.json", "../conformance/golden/presets/presets.db")
}
