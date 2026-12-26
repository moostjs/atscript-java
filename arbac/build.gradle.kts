plugins {
  `java-library`
  `java-test-fixtures`
}

description = "Roles and what they allow: actions, rows, fields and relations."

dependencies {
  api(project(":atscript-db"))
  implementation(project(":atscript-query"))
  testImplementation(project(":atscript-query"))
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
  testImplementation("com.zaxxer:HikariCP:7.0.2")
}

tasks.test {
  inputs.files(
      "../conformance/golden/arbac.json", "../conformance/golden/sqlite/arbac.json",
      "../conformance/golden/sqlite/tables.db", "../conformance/golden/sqlite/graph.json",
      "../conformance/golden/users/answers.json", "../conformance/golden/users/graph.json",
      "../conformance/golden/users/users.db", "../conformance/golden/owners/graph.json")
  // Another recording of conformance/arbac-tables.ts: -Parbac.cases=/path
  providers.gradleProperty("arbac.cases").orNull?.let {
    inputs.file(it)
    systemProperty("arbac.cases", it)
  }
  // All differences, in a file: -Parbac.report=/path
  providers.gradleProperty("arbac.report").orNull?.let { systemProperty("arbac.report", it) }
}

// (they are for the tests of this repository)
(components["java"] as AdhocComponentWithVariants).apply {
  listOf("testFixturesApiElements", "testFixturesRuntimeElements").forEach {
    withVariantsFromConfiguration(configurations[it]) { skip() }
  }
}
