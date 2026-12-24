plugins {
  java
  id("org.springframework.boot") version "4.2.1"
  id("dev.atscript") version "0.1.2"
  id("com.github.node-gradle.node") version "7.1.0"
}

repositories { mavenCentral() }

tasks.withType<JavaCompile> { options.release = 17 }

atscript { packageName = "com.example.shop.models" }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation("dev.atscript:atscript-spring-boot-starter:0.1.2")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  runtimeOnly("org.xerial:sqlite-jdbc:3.55.0.0")
}

// Node, for the Atscript tools: fetched into .gradle/ by the build, nothing has to be installed.
node {
  download = true
  version = "24.24.0"
}

val fetchedNode = tasks.nodeSetup.flatMap { it.nodeDir }.map { dir ->
  dir.file(if (System.getProperty("os.name").startsWith("Windows")) "node.exe" else "bin/node").asFile.path
}
atscript { node = fetchedNode }
tasks.generateAtscript { dependsOn(tasks.npmInstall) }

// gradle syncDatabase: creates the tables, and changes them after a change of the models.
tasks.register<com.github.gradle.node.npm.task.NpxTask>("syncDatabase") {
  dependsOn(tasks.npmInstall)
  command = "asc"
  args = listOf("db", "sync", "--yes")
}

// gradle client: shows the web page, in a second terminal beside bootRun.
tasks.register<com.github.gradle.node.npm.task.NpmTask>("client") {
  dependsOn(tasks.npmInstall)
  args = listOf("run", "client")
}
