plugins { `java-library` }

description = "The query language of Atscript DB: URL syntax, filters and aggregates."

dependencies { api(project(":atscript-runtime")) }

tasks.test {
  inputs.dir("../conformance/golden/query")
  // Other corpora of conformance/query.ts: -Pconformance.dirs=/path/a,/path/b
  providers.gradleProperty("conformance.dirs").orNull?.let { systemProperty("conformance.dirs", it) }
  maxHeapSize = "1g"
}
