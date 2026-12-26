plugins { `java-library` }

description = "Atscript tables in PostgreSQL, MySQL, MariaDB, SQL Server, SQLite or MongoDB, read and written as their clients ask."

dependencies {
  api(project(":atscript-runtime"))
  implementation(project(":atscript-query"))
  implementation("org.postgresql:postgresql:42.7.15")
  // (an application on SQLite brings the driver)
  compileOnly("org.xerial:sqlite-jdbc:3.55.0.0")
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
  // (and so does one on MongoDB; the version of Spring Boot)
  compileOnly("org.mongodb:mongodb-driver-sync:5.13.0")
  testImplementation("org.mongodb:mongodb-driver-sync:5.13.0")
  testRuntimeOnly("com.mysql:mysql-connector-j:26.10.0")
  testRuntimeOnly("org.mariadb.jdbc:mariadb-java-client:3.5.11")
  testRuntimeOnly("com.microsoft.sqlserver:mssql-jdbc:13.6.3.jre11")
  testImplementation("com.networknt:json-schema-validator:3.0.9")
  testImplementation("com.zaxxer:HikariCP:7.0.2")
}

// (schemas are read from resources)
sourceSets.test {
  resources {
    srcDir("../conformance/golden")
    include("tables/graph.json", "tables/schemas.json")
  }
}

tasks.test {
  maxParallelForks = 4
  inputs.dir("../conformance/golden/tables")
  inputs.dir("../conformance/golden/sqlite")
  inputs.dir("../conformance/golden/owners")
  inputs.files("../conformance/golden/search.json", "../conformance/golden/lists.json")
  // Another export of conformance/db.ts: -Ptables.dir=/path
  providers.gradleProperty("tables.dir").orNull?.let {
    inputs.dir(it)
    systemProperty("tables.dir", it)
  }
  // Answers recorded with --database, and that database: LIVE_DATABASE=jdbc:postgresql://…
  // (the tests read it from there: all can see the arguments of a program)
  providers.environmentVariable("LIVE_DATABASE").orNull?.let {
    systemProperty("database.kind", it.substringBefore("//"))
    // (what is in the database is no input Gradle knows of)
    outputs.upToDateWhen { false }
  }
  // All differences, in a file: -Ptables.report=/path
  providers.gradleProperty("tables.report").orNull?.let { systemProperty("tables.report", it) }
}
