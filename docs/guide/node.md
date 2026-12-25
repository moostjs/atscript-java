---
outline: deep
---

# Node and npm for Java Developers

You don't have to become a JavaScript developer to use Atscript. The compiler for `.as` files happens to run on [Node](https://nodejs.org), as the compiler for Java runs on the JVM, and your build takes care of it. Read this page when you want to know what goes on, or when something does not work.

**The running application is plain Java.** The machine it runs on needs no Node.

## What Node does here

| When | What runs | Who starts it |
| --- | --- | --- |
| before Java is compiled | the generator makes records from the models | the Gradle or Maven plugin |
| when a model with a table changed | `npx asc db sync` changes the database | you, or your deployment |
| only with the Atscript UI | Vite builds the web page | you, or your build |

## Getting Node

There are two ways. Choose what suits you; you can change your mind later.

### The build fetches it

Nothing to install. The build downloads Node into the project folder, and with it the tools listed in `package.json`:

::: code-group

```kotlin [build.gradle.kts]
plugins {
  id("com.github.node-gradle.node") version "7.1.0"
}

node {
  download = true
  version = "24.24.0"
}

val fetchedNode = tasks.nodeSetup.flatMap { it.nodeDir }.map { dir ->
  dir.file(if (System.getProperty("os.name").startsWith("Windows")) "node.exe" else "bin/node").asFile.path
}
atscript { node = fetchedNode }
tasks.generateAtscript { dependsOn(tasks.npmInstall) }

tasks.register<com.github.gradle.node.npm.task.NpxTask>("syncDatabase") {
  dependsOn(tasks.npmInstall)
  command = "asc"
  args = listOf("db", "sync", "--yes")
}
```

```xml [pom.xml]
<!-- before the atscript-maven-plugin, whose <node> is ${project.basedir}/.node/node/node -->
<plugin>
  <groupId>com.github.eirslett</groupId>
  <artifactId>frontend-maven-plugin</artifactId>
  <version>2.0.2</version>
  <configuration>
    <nodeVersion>v24.24.0</nodeVersion>
    <installDirectory>${project.basedir}/.node</installDirectory>
  </configuration>
  <executions>
    <execution>
      <id>fetch-node</id>
      <phase>initialize</phase>
      <goals><goal>install-node-and-npm</goal></goals>
    </execution>
    <execution>
      <id>fetch-tools</id>
      <phase>initialize</phase>
      <goals><goal>npm</goal></goals>
    </execution>
    <execution>
      <id>sync-database</id>
      <phase>none</phase>
      <goals><goal>npx</goal></goals>
      <configuration><arguments>asc db sync --yes</arguments></configuration>
    </execution>
  </executions>
</plugin>
```

:::

The download is about 50 MB, once: both plugins keep it for other projects.

The [example](https://github.com/moostjs/atscript-java/tree/main/example) has both files complete.

### You install it

Better when you also work on the web page. Take the installer of the LTS version from [nodejs.org](https://nodejs.org/en/download), which also tells how to do it on Linux. Or:

::: code-group

```bash [macOS]
brew install node
```

```bash [Windows]
winget install OpenJS.NodeJS.LTS
```
:::

`node --version` should then say 22 or later. npm comes with it. Run `npm install` in the project once, and leave the plugin that fetches Node out of your build.

::: warning One Node for a project
Use the one the build fetched, or your own, but not both in turn: drivers such as `better-sqlite3` are installed for one version of Node. After a change from one to the other, delete `node_modules`, and it is made anew.
:::

## The words

| Node | In the Java world |
| --- | --- |
| Node | the JVM: the program that runs the code |
| npm | the part of Maven or Gradle that fetches libraries. It is installed with Node |
| npmjs.com | Maven Central |
| `package.json` | the list of dependencies of a `pom.xml` |
| `package-lock.json` | the exact versions that were fetched, so that everyone gets the same ones |
| `node_modules` | the local repository, but in the project folder |
| `npx <tool>` | runs a program from `node_modules` |
| `--save-dev` | a dependency for building, not for running |

## The commands

With an installed Node you can also run the tools yourself; [`asc db sync`](https://db.atscript.dev/sync/cli) has more options. When the build fetches Node, the right column does the same.

| Command | When | With the build |
| --- | --- | --- |
| `npm install` | after a fresh clone, or when `package.json` changed | happens by itself |
| `npx asc db sync` | after a change of a model with a table. Shows the plan and applies it. It asks first only if something is deleted, or a type, a key or a view changes | `gradle syncDatabase`, `mvn frontend:npx@sync-database`. They do not ask |
| `npx asc db sync --dry-run` | to see the plan, and change nothing | another task or execution with `--dry-run` instead of `--yes` |
| `npm install --save-dev <package>` | to add a package of the Atscript tools | write it with its version into `devDependencies` of `package.json`; the next build fetches it |

## What to commit

Commit `package.json`, `package-lock.json` and `atscript.config.mjs`. Put `node_modules` (and `.node`, with Maven) into `.gitignore`, beside `build` or `target`: it is as easy to fetch again as a local Maven repository.

## The packages

| Package | For |
| --- | --- |
| `@atscript/java` | generates the Java classes. It has the version of the Java libraries: name it exactly, without `^`, and raise both together |
| `@atscript/core`, `@atscript/typescript` | read `.as` files, and hold the program `asc` |
| `@atscript/db` | the `@db.*` annotations, and what `asc db sync` does |
| `@atscript/db-postgres`, `-mysql`, `-sqlite`, `-mongo` | the same for your database; one of them, with its driver |
| `@atscript/ui` | the `@ui.*` annotations, for tables and forms |

## On a build server

A build that fetches Node needs nothing more on a build server than access to nodejs.org and npmjs.com.

Without access to these two, use a mirror (see below), as you may do for Maven Central. Where Node is not allowed at all, [commit the generated classes](/guide/setup#building-where-there-is-no-node).

## When something goes wrong

- **The download of Node hangs or is refused**: a company proxy, most often. Both plugins can use a mirror (`distBaseUrl` for Gradle, `nodeDownloadRoot` for Maven), and npm one with `registry=…` in a file `.npmrc`.
- **"Node could not be started"**, though it works in a terminal: the IDE or the Gradle daemon was started before Node was installed. Restart it, or give the full path with `node` in the [settings of the plugin](/guide/setup#gradle).
- **"The package @atscript/java is not installed"**: `npm install` has not run in this folder.
- **The generated classes do not compile**, as with "cannot find symbol: class AtEnum": `@atscript/java` is newer than the Java libraries. Give both the same version.
- **A message that names `better_sqlite3.node`** or "compiled against a different Node.js version": the packages were installed with another Node than the one that runs now. Delete `node_modules` and build again.
- **`Product` is unknown in the IDE**: build once, then let the IDE load the Gradle or Maven project again.

## See also

- [Quick Start](/guide/quick-start)
- [Setup](/guide/setup)
