plugins { `java-library` }

description = "Spring Boot starter: workflows, as forms in several steps, for the clients of @atscript/vue-wf."

dependencies {
  api(project(":atscript-spring-boot-starter"))
  api(project(":atscript-workflow"))
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test { inputs.dir("../conformance/golden/workflows") }
