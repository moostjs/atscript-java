plugins { `java-library` }

description = "Users with passwords, second factors and sessions, in the tables of @aooth/user and @aooth/auth."

dependencies {
  api(project(":atscript-runtime"))
  api(project(":atscript-db"))
  // (scrypt: the JDK has none)
  implementation("org.bouncycastle:bcprov-jdk18on:1.87")
  testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test { inputs.dir("../conformance/golden/accounts") }
