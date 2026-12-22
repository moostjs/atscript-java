rootProject.name = "atscript-java"

include("runtime")
project(":runtime").name = "atscript-runtime"

dependencyResolutionManagement {
  repositories { mavenCentral() }
}
