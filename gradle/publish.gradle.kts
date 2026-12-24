// How a module is published: into build/central, from where scripts/central.mjs uploads it. Signed where there
// is a key: SIGNING_KEY_ID (one of gpg), or SIGNING_KEY (the armored text) and SIGNING_PASSWORD.
apply(plugin = "signing")

configure<JavaPluginExtension> { withJavadocJar() }

tasks.withType<Javadoc>().configureEach {
  (options as StandardJavadocDocletOptions).apply {
    encoding = "UTF-8"
    addStringOption("Xdoclint:all,-missing", "-quiet")
  }
}

configure<PublishingExtension> {
  repositories {
    maven {
      name = "central"
      url = uri(file("${rootDir.path.removeSuffix("/gradle-plugin")}/build/central"))
    }
  }
  // (a Gradle plugin makes its own)
  if (!plugins.hasPlugin("java-gradle-plugin")) {
    publications.create<MavenPublication>("maven") { from(components["java"]) }
  }
  publications.withType<MavenPublication>().configureEach {
    pom {
      name = artifactId
      description = provider { project.description }
      url = "https://java.atscript.dev"
      licenses {
        license {
          name = "MIT"
          url = "https://opensource.org/license/mit"
        }
      }
      developers {
        developer {
          id = "moostjs"
          url = "https://github.com/moostjs"
        }
      }
      scm {
        url = "https://github.com/moostjs/atscript-java"
        connection = "scm:git:https://github.com/moostjs/atscript-java.git"
        developerConnection = "scm:git:ssh://git@github.com/moostjs/atscript-java.git"
      }
    }
  }
}

configure<SigningExtension> {
  val id = providers.environmentVariable("SIGNING_KEY_ID").orNull
  val key = providers.environmentVariable("SIGNING_KEY").orNull
  if (id != null) {
    // (gpg signs: the key stays with it, and its passphrase too)
    extra["signing.gnupg.keyName"] = id
    useGpgCmd()
  } else if (key != null) {
    useInMemoryPgpKeys(key, providers.environmentVariable("SIGNING_PASSWORD").orNull ?: "")
  }
  if (id != null || key != null) {
    sign(extensions.getByType<PublishingExtension>().publications)
  }
}
