// (the pilot is built with it, as any application)
pluginManagement { includeBuild("gradle-plugin") }

rootProject.name = "atscript-java"

include("runtime")
project(":runtime").name = "atscript-runtime"
include("conformance")
include("query")
project(":query").name = "atscript-query"
include("db")
project(":db").name = "atscript-db"
include("arbac")
project(":arbac").name = "atscript-arbac"
include("spring")
project(":spring").name = "atscript-spring-boot-starter"
include("arbac-spring")
project(":arbac-spring").name = "atscript-arbac-spring-boot-starter"
include("maven-plugin")
project(":maven-plugin").name = "atscript-maven-plugin"
include("pilot")
include("benchmarks")
// (needs the repository beside this one)
if (file("../as-test/packages/db-ops/src").exists()) {
  include("as-test")
}

dependencyResolutionManagement {
  repositories { mavenCentral() }
}
