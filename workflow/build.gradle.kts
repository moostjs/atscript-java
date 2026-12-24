plugins { `java-library` }

description = "Forms in several steps: workflows that stop for input and go on with the next request."

dependencies {
  api(project(":atscript-runtime"))
  api(project(":atscript-db"))
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test {
  inputs.dir("../conformance/golden/workflows")
  // (others that conformance/workflows.ts recorded)
  providers.gradleProperty("workflows.dir").orNull?.let { systemProperty("workflows.dir", it) }
}
