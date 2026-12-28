# presets and OpenAPI

## Saved table presets

Users save the columns, filters, sorting, groups and chart choices (`<AsChart name>`) of a table, for `<AsPresetPicker>` of `@atscript/vue-table`.

```atscript
import { AsPresetEntry } from '@atscript/java/presets'

@db.table 'as_presets'
export interface TablePreset extends AsPresetEntry {}
```

```java
@RestController
@RequestMapping("/api/presets")
class PresetsController extends AtPresetsController<TablePreset> {
  PresetsController(Database database) { super(TablePreset.TYPE, database); }
}
```

```vue
<AsTableRoot url="/api/customers" :preset="{ url: '/api/presets', app: 'crm', tableKey: 'customers' }">
```

| # | Rule |
| --- | --- |
| 1 | Someone has to be signed in: `currentUser()` is the name of Spring Security, and nobody gets a 401. In an app without sign-in override it: `return "guest";`. |
| 2 | That name is stored: it must never change, and never go to another user. An email address is a bad one. |
| 3 | With roles add `.allow("TablePreset", "*")`: users still reach only their own rows and shared ones. `rules()` cannot be overridden. |
| 4 | Everyone may share presets with all. Override `canPublish(app, tableKey, user)`; also `presetLimit` (10) and `userLabel`. |
| 5 | A query without `app` and `tableKey` is a 400 `missing_scope`. |
| 6 | Run `asc db sync` after adding the model. |

## OpenAPI

Add `org.springdoc:springdoc-openapi-starter-webmvc-ui:3.3.0`, and nothing else: tables, lists, actions and endpoints with generated records are described at `/v3/api-docs`, with `Customer.Row`, `.Input`, `.Patch` and `.Related` for each table.

| # | Rule |
| --- | --- |
| 1 | It needs OpenAPI 3.1, the default. `springdoc.api-docs.version=openapi_3_0` switches the descriptions off. |
| 2 | The document is one for all: it names fields and tables that rules and roles hide. Close it with Spring Security where that matters. |
| 3 | No `@Schema` on models: labels and limits come from the `.as` file. |
| 4 | `@meta.default` is only shown, as `default` of a field in `.Input`: the server does not fill it in. `@db.default` does. |

Without Spring: `Booking.TYPE.node().jsonSchema()` gives a complete JSON Schema with `$defs`; `TableSchemas.of(AtTable.of(Customer.TYPE.node()))` the ones of a table.

See also: https://java.atscript.dev/tables/presets, https://java.atscript.dev/models/openapi
