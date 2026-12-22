plugins { `java-library` }

description = "The query language of Atscript DB: URL syntax, filters and aggregates."

dependencies { api(project(":atscript-runtime")) }

tasks.test { inputs.dir("../conformance/golden/query") }
