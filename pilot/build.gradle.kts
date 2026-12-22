// The app the Spring integration is developed in: `dev.atscript.spring` becomes the starter.
plugins {
  java
  id("org.springframework.boot")
}

val generated = layout.buildDirectory.dir("generated/atscript")

val generateModels by tasks.registering(Exec::class) {
  inputs.dir("src/main/atscript")
  inputs.dir("../packages/java/src")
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
  implementation(project(":atscript-runtime"))
  implementation(project(":atscript-db"))
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
}
