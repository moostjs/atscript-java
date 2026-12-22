plugins { `java-library` }

dependencies {
  // (annotations only: generated classes say what may be null)
  api("org.jspecify:jspecify:1.0.1")
}

description = "Atscript models at run time: type graph, metadata, validator and serializer."

tasks.test {
  inputs.dir("../conformance/golden")
  // Other corpora of conformance/export.ts: -Pconformance.dirs=/path/a,/path/b
  providers.gradleProperty("conformance.dirs").orNull?.let { systemProperty("conformance.dirs", it) }
  maxHeapSize = "1g"
}
