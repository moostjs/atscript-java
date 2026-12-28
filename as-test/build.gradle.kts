// The server the HTTP tests of the `as-test` repository run against: its models, in Java.
plugins {
  java
  id("org.springframework.boot")
}

// -Pdatabase=sqlite, mysql, mssql or mongodb for a server of that one: what is generated depends on the database
val database = providers.gradleProperty("database").getOrElse("postgres")
val generated = layout.buildDirectory.dir("generated/$database")
// (-Pas-test=<folder> for another checkout)
val models = rootDir.resolve(providers.gradleProperty("as-test").getOrElse("../as-test")).resolve("packages/db-ops/src")

val generateModels by tasks.registering(Exec::class) {
  inputs.dir(models)
  inputs.dir("../packages/java/src")
  inputs.dir("src")
  inputs.files("generate.ts", "models.ts", "../conformance/space.ts", "../pnpm-lock.yaml")
  outputs.dir(generated)
  commandLine("node", "generate.ts", "--root", models.path, "--out", generated.get().asFile.path,
    "--database", database)
  inputs.property("database", database)
}

sourceSets.main {
  java.srcDir("src/$database/java")
  java.srcDir(files(generated.map { it.dir("java") }).builtBy(generateModels))
  resources.srcDir(files(generated.map { it.dir("resources") }).builtBy(generateModels))
}

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation(project(":atscript-spring-boot-starter"))
  implementation(project(":atscript-query"))
  implementation(project(":atscript-auth"))
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  implementation("org.springframework.boot:spring-boot-starter-mongodb")
  runtimeOnly("org.postgresql:postgresql")
  runtimeOnly("org.xerial:sqlite-jdbc:3.55.0.0")
  runtimeOnly("com.mysql:mysql-connector-j")
  runtimeOnly("org.mariadb.jdbc:mariadb-java-client")
  runtimeOnly("com.microsoft.sqlserver:mssql-jdbc")
}

tasks.bootJar { archiveClassifier = database }
