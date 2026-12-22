rootProject.name = "atscript-java"

include("runtime")
project(":runtime").name = "atscript-runtime"
include("conformance")
include("query")
project(":query").name = "atscript-query"
include("pilot")
include("benchmarks")

dependencyResolutionManagement {
  repositories { mavenCentral() }
}
