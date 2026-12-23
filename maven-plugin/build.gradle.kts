plugins { `java-library` }

description = "Maven plugin: generates Java classes from Atscript models."

dependencies {
  compileOnly("org.apache.maven:maven-plugin-api:3.9.12")
  compileOnly("org.apache.maven:maven-core:3.9.12")
}

tasks.processResources {
  val version = project.version.toString()
  inputs.property("version", version)
  filesMatching("META-INF/maven/plugin.xml") { filter { it.replace("@version@", version) } }
}

configure<PublishingExtension> {
  publications.named<MavenPublication>("maven") { pom.packaging = "maven-plugin" }
}
