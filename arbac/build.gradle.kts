plugins { `java-library` }

description = "Roles and what they allow: actions, rows, fields and relations."

dependencies {
  api(project(":atscript-db"))
  testImplementation(project(":atscript-runtime"))
}

tasks.test { inputs.files("../conformance/golden/arbac.json") }
