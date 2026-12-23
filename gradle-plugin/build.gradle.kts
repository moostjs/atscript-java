plugins {
  `java-gradle-plugin`
  `maven-publish`
}
apply(from = "../gradle/publish.gradle.kts")

description = "Gradle plugin: generates Java classes from Atscript models."
group = "dev.atscript"
version =
    file("../gradle.properties").readLines()
        .first { it.startsWith("atscriptJavaVersion=") }.substringAfter("=")

java { withSourcesJar() }

tasks.withType<JavaCompile>().configureEach {
  options.release = 17
  options.encoding = "UTF-8"
  options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing,-this-escape", "-Werror"))
}

gradlePlugin {
  plugins.create("atscript") {
    id = "dev.atscript"
    implementationClass = "dev.atscript.gradle.AtscriptPlugin"
    displayName = "Atscript"
    description = project.description
  }
}

dependencies {
  testImplementation(platform("org.junit:junit-bom:6.1.0"))
  testImplementation("org.junit.jupiter:junit-jupiter")
  testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
