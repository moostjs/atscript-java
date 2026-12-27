---
name: atscript-java
description: >-
  Use for Spring Boot apps with the dev.atscript libraries (Atscript for Java):
  Gradle plugin dev.atscript, atscript-maven-plugin, atscript-spring-boot-starter
  and the arbac, auth, workflow and mcp starters, npm @atscript/java, .as models in
  src/main/atscript, "cannot find symbol" on generated classes. Covers
  generated records (TYPE, parseJson, ValidationException, Translator),
  AtTableController, AtReadOnlyTableController, AtListController,
  AtPresetsController, Rows, Take, Database, @AtAction, @AtRefusal, ReadRules,
  WriteRules, ActionRules, Arbac, Role, Scope, Access, Grant, CurrentAccess,
  CurrentSubject, UserTable, rowOwner, @ArbacResource, @ArbacAction, @ArbacPublic,
  AtSignIn, AtAuthController, Users, Sessions, Passkeys, Factors, @AtWorkflows, @AtFlow,
  @AtStep, AtWorkflowController, FieldCipher, Embedding, @AtTool (MCP), springdoc.
  Out of scope: .as syntax, @meta.*, @expect.* (skill atscript); @db.*, query
  URLs, asc db sync (atscript-db); browser forms and tables (atscript-ui);
  TypeScript servers.
---

# atscript-java

One `.as` model gives a Spring Boot app its Java records, validation, REST endpoints and what the Atscript tables and forms in the browser need. Java 17+, Spring Boot 4 with Spring MVC (no WebFlux, no Boot 3). PostgreSQL, MySQL, MariaDB, SQL Server, SQLite, MongoDB.

Models and queries are the same as on a TypeScript server. This skill has only the Java side; add the others when the task needs them:

```bash
npx skills add moostjs/atscript      # .as syntax, @meta.*, @expect.*, @normalize.*
npx skills add moostjs/atscript-db   # @db.*, relations, query URLs, asc db sync
npx skills add moostjs/atscript-ui   # @ui.*, @wf.*, Vue and React components
```

## What to add

| For | Artifact (`dev.atscript:`) |
| --- | --- |
| tables, lists, actions, presets, OpenAPI | `atscript-spring-boot-starter` |
| roles | `atscript-arbac-spring-boot-starter` |
| users who sign in | `atscript-auth-spring-boot-starter` (brings the workflow starter and Spring Security) |
| forms in several steps | `atscript-workflow-spring-boot-starter` |
| tools for AI assistants (MCP) | `atscript-mcp-spring-boot-starter` |
| generating the classes | Gradle plugin `dev.atscript`, or `atscript-maven-plugin`, and npm `@atscript/java` |
| tables, or only types, without Spring | `atscript-db`, `atscript-runtime` |

The arbac, auth, workflow and mcp starters bring the first one. The database driver and `spring-boot-starter-jdbc` (or `-mongodb`) are extra: [setup.md](references/setup.md).

## Quick start

```atscript
// src/main/atscript/product.as
@db.table 'products'
export interface Product {
    @meta.id
    @db.default.increment
    id: number.int
    @meta.label 'Name'
    @expect.minLength 2, 'Give at least two letters'
    name: string.required
    @meta.label 'In stock'
    @expect.min 0
    stock: number.int
}
```

```java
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

After each change of a model with a table: build (makes the records), then `asc db sync` (changes the database). Neither does the work of the other.

## Rules that prevent damage

| # | Rule |
| --- | --- |
| 1 | **A table controller is open to everyone who reaches its path**, for reading and writing. The auth starter only asks that somebody is signed in. Add [roles](references/roles.md), or [rules by hand](references/rules.md), before the app goes online. |
| 2 | `db.adapter` in `atscript.config` must be the database the app runs on, also in tests: the classes are generated for its columns. |
| 3 | npm `@atscript/java` has exactly the version of the Java libraries and the build plugin, without `^`. Raise all together. |
| 4 | The app never creates or changes a table. `asc db sync` does, and **drops a field that left the model, with its data**: read the plan of `--dry-run` first. |
| 5 | **`Rows` asks no roles and no rules.** For work on behalf of a user take `access.rows(rows, grant)` or `rows.within(…)`. → [rows.md](references/rows.md) |
| 6 | A write that finds no row is no error: look at `matched()` (`matchedCount` over HTTP). |
| 7 | Change a number with `$inc`, and put the condition into the filter of `updateMany`. Never read, compute and write back. |
| 8 | `decimal` is `BigDecimal` in Java and text in JSON. A `double` for it is refused; compare with `compareTo`. |
| 9 | Hiding or filtering what is read does not limit what is stored in hand-written rules: that is `WriteRules`. → [rules.md](references/rules.md) |
| 10 | `Role` and `Scope` exist in Spring too: import `dev.atscript.arbac.Role` and `dev.atscript.arbac.Scope`. |
| 11 | A workflow starts with a token that can be sent again and again. Before a step that pays, creates or lets someone in: `run.keepIn(…)`. → [workflows.md](references/workflows.md) |
| 12 | Never edit generated classes, and never write a DTO or entity beside them: add to the model. |
| 13 | A query without `$limit` gives 1,000 rows at most, but a client may ask for any number: cap it in `ReadRules.controls`. |

## Packages

| Import from | |
| --- | --- |
| `dev.atscript` | `AtType`, `AtNode`, `ValidationException`, `ValidationError`, `ValidatorOptions`, `Normalizer`, `Translator` |
| `dev.atscript.db` | `Database`, `Rows`, `Take`, `ReadRules`, `WriteRules`, `ActionRules`, `WriteAction`, `QueryKind`, `ActionRow`, `ActionTarget`, `ActionRun`, `RowIdUse`, `RequestException`, `FieldCipher`, `Embedding` |
| `dev.atscript.spring` | the table, list and presets controllers, `@AtAction`, `@AtRefusal`, `@AtClientAction`, `@AtActionsFrom`, `@ActionId`, `@ActionInput`, `TableGuard`, `LateBodyCheck` |
| `dev.atscript.arbac` | `Arbac`, `Role`, `Scope`, `Access`, `Grant`, `Subject`, `UserTable` |
| `dev.atscript.arbac.spring` | `CurrentAccess`, `CurrentSubject`, `@ArbacResource`, `@ArbacAction`, `@ArbacPublic` |
| `dev.atscript.auth` | `Users`, `User`, `Sessions`, `Session`, `SessionInfo`, `TableSessions`, `Refresh`, `PasswordRule`, `Lockout`, `Passkeys`, `Passkey`, `RecoveryCodes`, `UserException` |
| `dev.atscript.auth.spring` | `AtSignIn`, `AtAuthController`, `AtscriptSignIn`, `Factors`, `SignInMessage`, `SignInState`, `Counters`, … |
| `dev.atscript.workflow` | `Flow`, `StepRun`, `Pause`, `Finish`, `Go`, `FormInput`, `Outlet`, `HeldStates`, `TableStates`, `StateStrategy`, `WorkflowTrigger` |
| `dev.atscript.workflow.spring` | `AtWorkflowController`, `@AtWorkflows`, `@AtFlow`, `@AtStep`, `@StepInput` |
| `dev.atscript.mcp.spring` | `@AtTool`, `ToolException` |

## References: load only what you need

| Domain | File | When |
| --- | --- | --- |
| Setup | [setup.md](references/setup.md) | new project; Gradle, Maven, `atscript.config`; Node in the build; choosing or changing the database; the build or the generated classes fail |
| Models | [models.md](references/models.md) | using a generated record, validating, own checks in an endpoint, reading labels, translating messages |
| Controllers | [controllers.md](references/controllers.md) | serving a table, view or fixed list; overriding a controller; requests and their errors |
| Totals | [totals.md](references/totals.md) | KPI tiles, charts, `<AsAnalyticalTable>`, a dashboard or sales page; `$groupBy` is refused |
| Rows | [rows.md](references/rows.md) | reading or writing a table in a service, job or action; transactions |
| Owners | [owners.md](references/owners.md) | many customers in one table; `@db.table.ownedBy`, `rowOwner()`, `OWNER_*` errors |
| Offline | [offline.md](references/offline.md) | `@db.http.offline`, `OfflineOwner`; rows in the browser without a network |
| Actions | [actions.md](references/actions.md) | a button for a row, a selection or a table; a form before it; refusing it on some rows |
| Rules | [rules.md](references/rules.md) | permissions without the roles starter; capping queries |
| Roles | [roles.md](references/roles.md) | the roles starter; row and field scopes; own endpoints under roles; 401, 403 or 500 from `ARBAC_*` |
| Users | [users.md](references/users.md) | setting up sign-in: models, beans, security, first user; managing users and tokens in code; going live |
| Sign-in | [sign-in.md](references/sign-in.md) | overriding `AtSignIn`: second factors, recovery, sign-up, invitations, messages, own forms |
| Workflows | [workflows.md](references/workflows.md) | a form in several steps, an approval, a link in an email |
| Assistants | [assistants.md](references/assistants.md) | tools for Claude, ChatGPT and others over MCP: `@AtTool`; Spring AI |
| Presets, OpenAPI | [presets-openapi.md](references/presets-openapi.md) | users save table views; Swagger UI, JSON Schema |

Documentation: https://java.atscript.dev (all of it as text: https://java.atscript.dev/llms-full.txt). Source and a small complete app: https://github.com/moostjs/atscript-java/tree/main/example. A large one: https://github.com/moostjs/atscript-java-demo.
