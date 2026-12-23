---
outline: deep
---

# Quick Start

A small shop: a table of products in SQLite, served by Spring Boot and shown in the browser, with one action and saved presets. The finished application is [`example/`](https://github.com/moostjs/atscript-java/tree/main/example) in the repository.

You need a JDK (17 or later) and Node 22 or later.

## 1. The packages for the build

In an empty folder:

```bash
npm init -y
npm install --save-dev @atscript/java @atscript/core @atscript/typescript \
  @atscript/db @atscript/db-sqlite better-sqlite3 @atscript/ui
```

`@atscript/java` generates the Java classes. The others read the models and create the tables.

## 2. The model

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

And where the tools find it:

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

## 3. The build

::: code-group

```kotlin [build.gradle.kts] example=build.gradle.kts
plugins {
  java
  id("org.springframework.boot") version "4.2.1"
  id("dev.atscript") version "0.1.0"
}

repositories { mavenCentral() }

tasks.withType<JavaCompile> { options.release = 17 }

atscript { packageName = "com.example.shop.models" }

dependencies {
  implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
  implementation("dev.atscript:atscript-spring-boot-starter:0.1.0")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")
  runtimeOnly("org.xerial:sqlite-jdbc:3.55.0.0")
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
    <atscript.version>0.1.0</atscript.version>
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
      <plugin>
        <groupId>dev.atscript</groupId>
        <artifactId>atscript-maven-plugin</artifactId>
        <version>${atscript.version}</version>
        <configuration>
          <packageName>com.example.shop.models</packageName>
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
npx asc db sync
gradle bootRun
```

```bash [Maven]
npx asc db sync
mvn spring-boot:run
```

:::

`asc db sync` shows what it is going to create and asks before it does.

```bash
curl -X POST localhost:8080/api/products -H 'content-type: application/json' \
  -d '{"name": "Assam", "price": "4.75", "kind": "tea", "stock": 3}'
curl 'localhost:8080/api/products/query?kind=tea'
```

A name of one letter is refused with 400 and `Give at least two letters`: the limits of the model hold on the server, whoever sends the request.

## 6. The table in the browser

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

The packages it needs and the setup of Vite are in [`example/client`](https://github.com/moostjs/atscript-java/tree/main/example/client) and in its `package.json`. How the tables are used and styled is described at [ui.atscript.dev](https://ui.atscript.dev).

The preset picker needs a second table and controller: see [Saved Table Presets](/tables/presets). Leave `:preset` and `<AsPresetPicker />` out to go without.

## After a change of the model

- The build generates the classes again by itself.
- Run `npx asc db sync` when the change concerns a table.

## Next

- [Setup](/guide/setup) for other databases and models from npm packages.
- [Table Controllers](/tables/controllers) for everything a controller answers.
- [Access Control](/access/) before the application goes online: until then everyone may read and write all products.
