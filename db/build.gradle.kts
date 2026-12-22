plugins { `java-library` }

description = "Atscript tables: layout, capabilities and the metadata clients read."

dependencies { api(project(":atscript-runtime")) }

tasks.test {
  inputs.dir("../conformance/golden/tables")
  // Another export of conformance/db.ts: -Ptables.dir=/path
  providers.gradleProperty("tables.dir").orNull?.let { systemProperty("tables.dir", it) }
}
