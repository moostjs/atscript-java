// `./gradlew :benchmarks:run` measures; `--args="valid"` picks benchmarks by name. Not published.
plugins { application }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation(project(":atscript-runtime"))
  implementation(project(":pilot"))
  implementation(project(":atscript-spring-boot-starter"))
  implementation("tools.jackson.core:jackson-databind")
  implementation("org.openjdk.jmh:jmh-core:1.37")
  annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

application { mainClass = "dev.atscript.benchmarks.ModelBenchmark" }
