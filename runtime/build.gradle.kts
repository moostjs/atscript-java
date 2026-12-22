plugins { `java-library` }

description = "Atscript models at run time: type graph, metadata, validator and serializer. No dependencies."

tasks.test {
  inputs.dir("../conformance/golden")
  // Other corpora of conformance/export.ts: -Pconformance.dirs=/path/a,/path/b
  providers.gradleProperty("conformance.dirs").orNull?.let { systemProperty("conformance.dirs", it) }
  maxHeapSize = "1g"
}
