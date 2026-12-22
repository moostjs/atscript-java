plugins { `java-library` }

description = "Atscript tables: reading them from PostgreSQL as their clients ask."

dependencies {
  api(project(":atscript-runtime"))
  implementation(project(":atscript-query"))
}

tasks.test {
  inputs.dir("../conformance/golden/tables")
  // Another export of conformance/db.ts: -Ptables.dir=/path
  providers.gradleProperty("tables.dir").orNull?.let { systemProperty("tables.dir", it) }
  // All differences, in a file: -Ptables.report=/path
  providers.gradleProperty("tables.report").orNull?.let { systemProperty("tables.report", it) }
}
