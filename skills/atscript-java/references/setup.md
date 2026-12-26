# setup (build, config, database)

```
build.gradle.kts, settings.gradle.kts   or pom.xml
package.json                            the Atscript tools (npm)
atscript.config.mjs                     models, plugins, database
src/main/atscript/*.as                  models
src/main/resources/application.properties
```

## package.json and atscript.config.mjs

```json
{
  "private": true,
  "devDependencies": {
    "@atscript/core": "^0.2.54",
    "@atscript/db": "^0.1.246",
    "@atscript/db-postgres": "^0.1.246",
    "@atscript/java": "0.1.4",
    "@atscript/typescript": "^0.2.54",
    "@atscript/ui": "^0.1.245",
    "pg": "^8.0.0"
  }
}
```

```js
import dbPlugin from '@atscript/db/plugin'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import ui from '@atscript/ui/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), PostgresPlugin(), ui()],
  db: { adapter: '@atscript/db-postgres', connection: process.env.DATABASE_URL },
}
```

An unknown annotation means a missing plugin:

| Annotations | Plugin |
| --- | --- |
| `@db.*` | `@atscript/db/plugin` |
| `@db.pg.*`, `@db.mysql.*`, `@db.mongo.*` | `PostgresPlugin`, `MysqlPlugin`, `MongoPlugin` from `@atscript/db-<name>/plugin`; none for SQLite |
| `@ui.*` | `@atscript/ui/plugin` |
| `@ui.form.fn.*` | `@atscript/ui-fns/plugin` beside it; in the browser `installDynamicResolver()` |
| `@wf.*` | `@atscript/moost-wf/plugin` |
| `@arbac.*`, `@aooth.*` | `@aooth/arbac-moost/plugin` |

No `ts()` plugin and no `npx asc` for the classes: the build plugin makes them.

## Gradle

```kotlin
plugins {
  java
  id("org.springframework.boot") version "4.2.1"
  id("dev.atscript") version "0.1.4"
  id("com.github.node-gradle.node") version "7.1.0"   // only to have the build fetch Node
}
repositories { mavenCentral() }

atscript { packageName = "com.acme.shop.models" }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation("dev.atscript:atscript-spring-boot-starter:0.1.4")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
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

`settings.gradle.kts` needs `pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }`: the plugin is in Maven Central. Other settings of `atscript { }`: `config`, `models`, `generator`.

## Maven

```xml
<plugin>
  <groupId>dev.atscript</groupId>
  <artifactId>atscript-maven-plugin</artifactId>
  <version>0.1.4</version>
  <configuration>
    <packageName>com.acme.shop.models</packageName>
    <node>${project.basedir}/.node/node/node</node>   <!-- only with a fetched Node -->
  </configuration>
  <executions><execution><goals><goal>generate</goal></goals></execution></executions>
</plugin>
```

To fetch Node, put `com.github.eirslett:frontend-maven-plugin` **before** it, with `installDirectory` `${project.basedir}/.node`, the goals `install-node-and-npm` and `npm` in the phase `initialize`, and an execution `sync-database` (phase `none`, goal `npx`, arguments `asc db sync --yes`). Copy it from https://github.com/moostjs/atscript-java/blob/main/example/pom.xml.

## Databases

| | Spring dependency | Address |
| --- | --- | --- |
| PostgreSQL | `spring-boot-starter-jdbc` (the driver comes along) | `spring.datasource.url=jdbc:postgresql://…` |
| SQLite | the same and `org.xerial:sqlite-jdbc` | `jdbc:sqlite:app.db?foreign_keys=true&transaction_mode=IMMEDIATE` |
| MySQL | the same and `com.mysql:mysql-connector-j` | `spring.datasource.url=jdbc:mysql://…` |
| MariaDB 11.4+ | the same and `org.mariadb.jdbc:mariadb-java-client` | `spring.datasource.url=jdbc:mariadb://…`; npm side as for MySQL, with a `mysql://` connection |
| SQL Server 2022+ | the same and `com.microsoft.sqlserver:mssql-jdbc` | `spring.datasource.url=jdbc:sqlserver://host:1433;databaseName=shop`; npm side `@atscript/db-mssql` with `MssqlPlugin()` from its `/plugin`, connection `mssql://user:password@host:1433/shop`. A server with a certificate of its own: `trustServerCertificate=true` in both |
| MongoDB | `spring-boot-starter-mongodb` | `spring.mongodb.uri=mongodb://host:27017/shop?replicaSet=rs0` |

The starter makes the `dev.atscript.db.Database` bean from them. The npm side needs the adapter and its driver (`pg`, `better-sqlite3`, `mysql2`, `mssql`, `mongodb`), and `connection` in the config the same database as Spring's address.

## Rules

| # | Rule |
| --- | --- |
| 1 | Change the database in three places at once: the config (adapter, plugin, connection), the Spring dependency, the address. Then build and sync. |
| 2 | Both parameters of the SQLite address are required: without foreign keys the connection is refused. |
| 3 | The MongoDB address must name a database. Without a replica set nothing is taken back when a write fails half way. |
| 4 | Several SQL databases: declare the `Database` bean yourself. SQL and MongoDB in one app: the SQL one is taken, unless you declare the bean. |
| 5 | `gradle syncDatabase` with `--yes` does not ask. Without it `asc db sync` asks only before it deletes something or changes a type, a key or a view; the rest is applied at once. For a database that matters run `npx asc db sync --dry-run` first. Flags and deployment: skill `moostjs/atscript-db`. |
| 6 | Models outside the project folder: `atscript { models.from("../models") }`, or a change goes unnoticed (Gradle). |
| 7 | One Node per project: after a change between a fetched and an installed Node delete `node_modules`. |
| 8 | Commit `package.json`, `package-lock.json`, `atscript.config.mjs`. Ignore `node_modules`, `.node`, `build`, `target`. |
| 9 | Node is needed for the build only (22 or later), never where the app runs. Where the build may not have it: `npx atscript-java --package com.acme.models --out src/main/java --resources src/main/resources` elsewhere, and commit the result. |
| 10 | Queries have `{`, `}`, `^`, `\|` in the URL, keys may have an encoded slash. The starter allows both on the embedded Tomcat; a proxy in front must let them pass. |
| 11 | SQL Server: text ignores case unless the field has `@db.column.collate 'binary'`; a search finds a new row some seconds later; set `READ_COMMITTED_SNAPSHOT ON`; `$regex` beyond a `LIKE` and `$vector` need 2025. |

## When it fails

| Message | Do |
| --- | --- |
| `cannot find symbol: class AtEnum`, or generated classes do not compile | give `@atscript/java` and the Java libraries one version |
| `Product` is unknown in the IDE | build once, then reload the project |
| `The package @atscript/java is not installed` | `npm install`, or let `generateAtscript` depend on `npmInstall` |
| `Node could not be started` | restart the IDE or the Gradle daemon, or give the full path as `node` |
| `better_sqlite3.node`, `compiled against a different Node.js version` | delete `node_modules`, build again |
| `has no encryption configuration` | `@db.encrypted` needs the key in the config too: [controllers.md](controllers.md#encrypted-fields-and-vector-search) |
| `has no table layout` | the model has no `@db.table`, or the config no `db` |
| no bean of type `Database` | `spring-boot-starter-jdbc` or `-mongodb`, or the address, is missing |

See also: https://java.atscript.dev/guide/setup, https://java.atscript.dev/guide/node (mirrors, build servers), https://java.atscript.dev/tables/databases
