rootProject.name = "atscript-java"

include("runtime")
project(":runtime").name = "atscript-runtime"
include("conformance")

dependencyResolutionManagement {
  repositories { mavenCentral() }
}
