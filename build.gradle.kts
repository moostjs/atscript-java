// (one version of the Spring Boot plugin for every module)
plugins { id("org.springframework.boot") version "4.2.1" apply false }

// Shared settings of every Java module: Java 17 bytecode, JUnit, UTF-8.
subprojects {
  group = "dev.atscript"
  version = rootProject.property("atscriptJavaVersion") as String

  plugins.withType<JavaPlugin> {
    extensions.configure<JavaPluginExtension> { withSourcesJar() }
    tasks.withType<JavaCompile>().configureEach {
      options.release = 17
      options.encoding = "UTF-8"
      options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing", "-Werror"))
    }
    dependencies {
      "testImplementation"(platform("org.junit:junit-bom:6.1.0"))
      "testImplementation"("org.junit.jupiter:junit-jupiter")
      "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }
    tasks.withType<Test>().configureEach {
      useJUnitPlatform()
      // (the free port is one of this address then: another program cannot have it there, and answer)
      systemProperty("server.address", "127.0.0.1")
      // On another Java than the one of the build: -Ptests.java=17
      providers.gradleProperty("tests.java").orNull?.let {
        val tools = project.extensions.getByType<JavaToolchainService>()
        javaLauncher = tools.launcherFor { languageVersion = JavaLanguageVersion.of(it) }
        doFirst { println("Java ${javaLauncher.get().metadata.javaRuntimeVersion}") }
      }
    }
  }

  // The modules others use: `./gradlew publish` puts them into build/central, as Maven Central takes them.
  plugins.withId("java-library") {
    if (name.startsWith("atscript-")) {
      apply(plugin = "maven-publish")
      apply(from = rootProject.file("gradle/publish.gradle.kts"))
    }
  }
}

// (a build of its own, so that the pilot can be built with it)
tasks.register("publish") { dependsOn(gradle.includedBuild("gradle-plugin").task(":publish")) }
tasks.register("build") { dependsOn(gradle.includedBuild("gradle-plugin").task(":build")) }
