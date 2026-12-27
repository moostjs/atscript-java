plugins { `java-library` }

description = "Spring Boot starter: methods as tools for AI assistants (MCP), with Atscript models as input and result."

dependencies {
  api(project(":atscript-spring-boot-starter"))
  api("org.springframework.ai:spring-ai-starter-mcp-server-webmvc:2.1.1")
  compileOnly("org.springframework.security:spring-security-core")
  // (an app with roles has it)
  compileOnly(project(":atscript-arbac-spring-boot-starter"))
  testImplementation(project(":conformance"))
  testImplementation(project(":atscript-arbac-spring-boot-starter"))
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-security")
}

tasks.test { inputs.files("../conformance/golden/tools.json") }
