---
outline: deep
---

# Setup

A project has three parts that belong together: the models, an `atscript.config`, and a build plugin that makes Java classes of the two.

## atscript.config

The settings of the Atscript tools: where the models are, what they may use, and which database they are for. The build plugin and `asc db sync` both read it, from the project folder or one around it. It is a JavaScript file; what stands behind `import` has to be [installed with npm](/guide/node).

```js
// atscript.config.mjs
import dbPlugin from '@atscript/db/plugin'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import ui from '@atscript/ui/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), PostgresPlugin(), ui()],
  db: { adapter: '@atscript/db-postgres', connection: process.env.DATABASE_URL },
}
```

- `db.adapter` decides which database the classes are generated for. It has to be the one the application runs on, also in tests.
- Leave out `ui()` when the models have no form or table annotations, and the database plugins when the models are only forms.

What each database needs in `application.properties` is on the page about [databases](/tables/databases).

## Gradle

```kotlin
plugins {
  java
  id("org.springframework.boot") version "4.2.1"
  id("dev.atscript") version "0.1.4"
}

repositories { mavenCentral() }

atscript { packageName = "com.example.shop.models" }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation("dev.atscript:atscript-spring-boot-starter:0.1.4")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
}
```

The plugin is in Maven Central, so `settings.gradle.kts` has to look there:

```kotlin [settings.gradle.kts] example=settings.gradle.kts
pluginManagement {
  repositories {
    mavenCentral()
    gradlePluginPortal()
  }
}

rootProject.name = "shop"
```

The task is `generateAtscript`; it runs before the project is compiled, and only when a model, the config or the installed packages changed.

| `atscript { … }` | Is | By default |
| --- | --- | --- |
| `packageName` | the Java package of the classes | – |
| `config` | the config file | the one Atscript tools find |
| `models` | the files a change of which makes the classes anew | every `.as` file of the project |
| `node` | the program that runs Node | `node` |
| `generator` | the script of the generator | that of `@atscript/java` in `node_modules` |

Models outside the project have to be named, or a change of them goes unnoticed: `models.from("../models")`.

## Maven

```xml
<plugin>
  <groupId>dev.atscript</groupId>
  <artifactId>atscript-maven-plugin</artifactId>
  <version>0.1.4</version>
  <configuration>
    <packageName>com.example.shop.models</packageName>
  </configuration>
  <executions>
    <execution>
      <goals><goal>generate</goal></goals>
    </execution>
  </executions>
</plugin>
```

`config`, `node` and `generator` can be set as for Gradle. The classes go to `target/generated-sources/atscript`.

## Building where there is no Node

The build can [fetch Node by itself](/guide/node#getting-node). Where even that is not allowed, generate the classes elsewhere and add them to the sources:

```bash
npx atscript-java --package com.example.shop.models --out src/main/java --resources src/main/resources
```

## Models from npm packages

A model may import from a package that exports `.as` files:

```atscript
import { Address } from '@acme/models/address'

@db.table 'customers'
export interface Customer {
    @meta.id
    id: number.int
    address: Address
}
```

The types of the package become classes below your own Java package, named after it. A table of a package can be extended by one of the application, as [saved presets](/tables/presets) do.

## The Database bean

The starter makes a `dev.atscript.db.Database` bean from the application's `DataSource` and transaction manager, or from `spring.mongodb.uri`. Reads and writes join a running `@Transactional` method.

- An application with several SQL databases declares the bean itself.
- An application with SQL and MongoDB gets the SQL one. It declares the bean when its Atscript tables are in MongoDB.

## Behind a proxy

The query language uses characters such as `{`, `}`, `^` and `|` in URLs, and keys may hold an encoded slash. The starter allows both on the embedded Tomcat. A proxy in front of the application has to let them pass too.

## See also

- [Quick Start](/guide/quick-start)
- [Node and npm for Java Developers](/guide/node)
- [Table Controllers](/tables/controllers)
- [All settings of the starters](/reference/settings)
