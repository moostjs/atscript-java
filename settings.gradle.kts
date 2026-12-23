rootProject.name = "atscript-java"

include("runtime")
project(":runtime").name = "atscript-runtime"
include("conformance")
include("query")
project(":query").name = "atscript-query"
include("db")
project(":db").name = "atscript-db"
include("spring")
project(":spring").name = "atscript-spring-boot-starter"
include("pilot")
include("benchmarks")
// (needs the repository beside this one)
if (file("../as-test/packages/db-ops/src").exists()) {
  include("as-test")
}

dependencyResolutionManagement {
  repositories { mavenCentral() }
}
