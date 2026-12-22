// Generated classes of the fixtures, tested against the golden corpus. Not published.
plugins { java }

val generated = layout.buildDirectory.dir("generated/atscript")

val generateModels by tasks.registering(Exec::class) {
  workingDir = rootDir
  inputs.dir("fixtures")
  inputs.dir("../packages/java/src")
  inputs.files("generate.ts", "annotations.ts", "../pnpm-lock.yaml")
  outputs.dir(generated)
  val out = generated.get().asFile
  doFirst { out.resolve("java").mkdirs() }
  commandLine("node", "conformance/generate.ts", "$out/java", "$out/resources")
}

sourceSets.main {
  java.srcDir(files(generated.map { it.dir("java") }).builtBy(generateModels))
  resources.srcDir(files(generated.map { it.dir("resources") }).builtBy(generateModels))
}

dependencies { implementation(project(":atscript-runtime")) }

tasks.test { inputs.dir("golden") }
