---
outline: deep
---

# Quick Start

A small shop: a table of products in SQLite, served by Spring Boot and shown in the browser, with one action and saved presets. The finished application is [`example/`](https://github.com/moostjs/atscript-java/tree/main/example) in the repository.

Would you rather see something finished first? [Run the demo](/guide/demo).

## Before you start

You need two things, and you most likely have them:

- a JDK, 17 or later,
- Gradle or Maven.

::: tip Never used Node or npm?
That's fine. The tools that read Atscript models run on Node, and the build below fetches it into the project folder by itself. You install nothing, and no step on this page needs an npm command. The finished application is plain Java.

Curious what happens there, or have Node already? See [Node and npm for Java Developers](/guide/node).
:::

The project looks like any Spring Boot project, with a folder for the models and two files for the tools:

```
shop/
├── build.gradle.kts, settings.gradle.kts   or pom.xml
├── atscript.config.mjs                     settings of the Atscript tools
├── package.json                            the Atscript tools and their versions
└── src/main/
    ├── atscript/product.as                 the model
    ├── java/com/example/shop/…             your code
    └── resources/application.properties
```

## 1. The build file

It is that of a Spring Boot application, with the Atscript starter, the plugin that generates the classes, and a plugin that fetches Node:

::: code-group

```kotlin [build.gradle.kts] example=build.gradle.kts
plugins {
  java
  id("org.springframework.boot") version "4.2.1"
  id("dev.atscript") version "0.1.4"
  id("com.github.node-gradle.node") version "7.1.0"
}

repositories { mavenCentral() }

tasks.withType<JavaCompile> { options.release = 17 }

atscript { packageName = "com.example.shop.models" }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation("dev.atscript:atscript-spring-boot-starter:0.1.4")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  runtimeOnly("org.xerial:sqlite-jdbc:3.55.0.0")
}

// Node, for the Atscript tools: fetched into .gradle/ by the build, nothing has to be installed.
node {
  download = true
  version = "24.24.0"
}

val fetchedNode = tasks.nodeSetup.flatMap { it.nodeDir }.map { dir ->
  dir.file(if (System.getProperty("os.name").startsWith("Windows")) "node.exe" else "bin/node").asFile.path
}
atscript { node = fetchedNode }
tasks.generateAtscript { dependsOn(tasks.npmInstall) }

// gradle syncDatabase: creates the tables, and changes them after a change of the models.
tasks.register<com.github.gradle.node.npm.task.NpxTask>("syncDatabase") {
  dependsOn(tasks.npmInstall)
  command = "asc"
  args = listOf("db", "sync", "--yes")
}

// gradle client: shows the web page, in a second terminal beside bootRun.
tasks.register<com.github.gradle.node.npm.task.NpmTask>("client") {
  dependsOn(tasks.npmInstall)
  args = listOf("run", "client")
}
```

```kotlin [settings.gradle.kts] example=settings.gradle.kts
pluginManagement {
  repositories {
    mavenCentral()
    gradlePluginPortal()
  }
}

rootProject.name = "shop"
```

```xml [pom.xml (Maven)] example=pom.xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.2.1</version>
    <relativePath/>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>shop</artifactId>
  <version>1.0.0</version>

  <properties>
    <java.version>17</java.version>
    <atscript.version>0.1.4</atscript.version>
  </properties>

  <dependencies>
    <dependency>
      <groupId>dev.atscript</groupId>
      <artifactId>atscript-spring-boot-starter</artifactId>
      <version>${atscript.version}</version>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-jdbc</artifactId>
    </dependency>
    <dependency>
      <groupId>org.xerial</groupId>
      <artifactId>sqlite-jdbc</artifactId>
      <version>3.55.0.0</version>
      <scope>runtime</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <!-- Node, for the Atscript tools: fetched into .node/ by the build, nothing has to be installed. -->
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
          <!-- mvn frontend:npx@sync-database: creates the tables, and changes them later -->
          <execution>
            <id>sync-database</id>
            <phase>none</phase>
            <goals><goal>npx</goal></goals>
            <configuration><arguments>asc db sync --yes</arguments></configuration>
          </execution>
          <!-- mvn frontend:npm@client: shows the web page, in a second terminal beside spring-boot:run -->
          <execution>
            <id>client</id>
            <phase>none</phase>
            <goals><goal>npm</goal></goals>
            <configuration><arguments>run client</arguments></configuration>
          </execution>
        </executions>
      </plugin>
      <plugin>
        <groupId>dev.atscript</groupId>
        <artifactId>atscript-maven-plugin</artifactId>
        <version>${atscript.version}</version>
        <configuration>
          <packageName>com.example.shop.models</packageName>
          <node>${project.basedir}/.node/node/node</node>
        </configuration>
        <executions>
          <execution>
            <goals><goal>generate</goal></goals>
          </execution>
        </executions>
      </plugin>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

:::

The database, in `src/main/resources/application.properties`:

```properties [application.properties] example=src/main/resources/application.properties
spring.datasource.url=jdbc:sqlite:shop.db?foreign_keys=true&transaction_mode=IMMEDIATE
```

## 2. The model

What a product is, once for Java, the database and the browser:

```atscript [src/main/atscript/product.as] example=src/main/atscript/product.as
@db.table 'products'
@db.http.path '/api/products'
export interface Product {
    @meta.id
    @db.default.increment
    @meta.label 'No.'
    id: number.int

    @meta.label 'Name'
    @expect.minLength 2, 'Give at least two letters'
    @db.index.unique
    name: string.required

    @meta.label 'Price'
    price: decimal

    @meta.label 'Kind'
    kind: 'tea' | 'coffee' | 'other'

    @meta.label 'In stock'
    @expect.min 0
    stock: number.int
}
```

The names before `:` are the fields, what follows is the [type](https://atscript.dev/packages/typescript/primitives). A [line with `@`](https://atscript.dev/packages/typescript/annotations-reference) says more about the field below it: a label for people, a limit, how it is stored.

## 3. The tools

Two small files. `package.json` lists the Atscript tools and their versions, as the `dependencies` of a build file do. The build reads it and fetches them:

```json [package.json]
{
  "name": "shop",
  "private": true,
  "devDependencies": {
    "@atscript/core": "^0.2.54",
    "@atscript/db": "^0.1.246",
    "@atscript/db-sqlite": "^0.1.246",
    "@atscript/java": "0.1.4",
    "@atscript/typescript": "^0.2.54",
    "@atscript/ui": "^0.1.245",
    "better-sqlite3": "^12.11.1"
  }
}
```

`@atscript/java` has the same version as the Java libraries. Raise both together.

The other one tells them where the models are, and which database they are for:

```js [atscript.config.mjs] example=atscript.config.mjs
import dbPlugin from '@atscript/db/plugin'
import ui from '@atscript/ui/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), ui()],
  // The tables are created here by `asc db sync`, and the Java classes are made for the same database.
  db: { adapter: '@atscript/db-sqlite', connection: 'shop.db' },
}
```

## 4. The server

Two classes in `src/main/java/com/example/shop`:

::: code-group

```java [ShopApplication.java] example=src/main/java/com/example/shop/ShopApplication.java
package com.example.shop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ShopApplication {
  public static void main(String[] args) {
    SpringApplication.run(ShopApplication.class, args);
  }
}
```

```java [ProductController.java] example=src/main/java/com/example/shop/ProductController.java
package com.example.shop;

import com.example.shop.models.Product;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtTableController;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {
  private final Rows<Product> products;

  ProductController(Database database) {
    super(Product.TYPE, database);
    this.products = Rows.of(Product.TYPE, database);
  }

  @PostMapping("/actions/restock")
  @AtAction(value = "restock", label = "Restock", prompt = "Add 10 of product $1?")
  void restock(@ActionId long id) {
    products.update(Map.of("id", id, "stock", Map.of("$inc", 10)));
  }
}
```

:::

`Product` is generated from the model. The method with `@AtAction` becomes a button in the table.

## 5. Create the table and start

::: code-group

```bash [Gradle]
gradle syncDatabase
gradle bootRun
```

```bash [Maven]
mvn package
mvn frontend:npx@sync-database
mvn spring-boot:run
```

:::

`syncDatabase` compares the models with the database and creates what is missing. The first build takes a little longer, because it fetches Node and the tools; later ones have them.

Before your code is compiled, the plugin has made `Product` and its types. Your IDE finds them in `build/generated` or `target/generated-sources` once the project was built.

Add a product, and ask for all teas:

```bash
curl -X POST localhost:8080/api/products -H 'content-type: application/json' \
  -d '{"name": "Assam", "price": "4.75", "kind": "tea", "stock": 3}'
curl 'localhost:8080/api/products/query?kind=tea'
```

A name of one letter is refused with 400 and `Give at least two letters`: the limits of the model hold on the server, whoever sends the request.

## 6. The table in the browser

You can stop here if your clients are not in a browser, or have a UI of their own. To get a table with filters, sorting and forms, use the Atscript components for [Vue](https://vuejs.org), a library for web pages. This is the one step in the world of the browser.

`/api/products/meta` tells the UI everything it has to know, so the page names only the address:

```vue [client/src/App.vue] example=client/src/App.vue
<script setup lang="ts">
import { AsPresetPicker, AsTable, AsTableRoot, createDefaultCellTypes } from '@atscript/vue-table'

const types = createDefaultCellTypes()
const preset = { url: '/api/presets', app: 'shop', tableKey: 'products' }
</script>

<template>
  <main class="h-screen p-$l flex flex-col gap-$m">
    <AsTableRoot url="/api/products" :types="types" :preset="preset">
      <AsPresetPicker />
      <AsTable
        class="flex-1 min-h-0"
        row-actions-column="last"
        :column-menu="{ sort: true, filters: true, hide: true }"
      />
    </AsTableRoot>
  </main>
</template>
```

The task `client` of your build does not work yet: it needs the script `"client": "vite client"`, more packages and the setup of Vite. Copy the [`package.json`](https://github.com/moostjs/atscript-java/blob/main/example/package.json) and the folder [`client`](https://github.com/moostjs/atscript-java/tree/main/example/client) of the example. Then `gradle client` or `mvn frontend:npm@client` shows the page at `http://localhost:5173`, in a second terminal beside the server.

How the tables are used and styled is described in the [docs of the components](https://ui.atscript.dev/tables/hello-world). They exist for [React](https://ui.atscript.dev/guide/installation-react) too.

The preset picker needs a second table and controller: see [Saved Table Presets](/tables/presets). Leave `:preset` and `<AsPresetPicker />` out to go without.

## After a change of the model

- The build generates the classes again by itself.
- Create or change the tables again, with `gradle syncDatabase` or `mvn frontend:npx@sync-database`. A field that left the model leaves the table too, with its data: before you do this to a database that matters, [look at the plan first](/guide/node#the-commands).

## Next

- [Setup](/guide/setup) for other databases, build servers and models from packages.
- [Table Controllers](/tables/controllers) for everything a controller answers.
- [Access Control](/access/) before the application goes online: until then everyone may read and write all products.
