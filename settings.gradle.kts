rootProject.name = "atscript-java"

include("runtime")
project(":runtime").name = "atscript-runtime"
include("conformance")
include("pilot")
include("benchmarks")

dependencyResolutionManagement {
  repositories { mavenCentral() }
}
