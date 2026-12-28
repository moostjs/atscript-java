---
outline: deep
---

# Saved Table Presets

Users of an Atscript table can save their columns, filters, sorting and groups as presets, and what they chose in a [chart with a name](https://ui.atscript.dev/tables/charts#name). In a Java Spring Boot app `AtPresetsController` stores them, as `@atscript/moost-ui-presets` does on a TypeScript server. The [preset picker](https://ui.atscript.dev/tables/presets) of `@atscript/vue-table` works with it unchanged.

## The table

The model comes with `@atscript/java`. Make a table of it among the app's own models, generate the classes and run `asc db sync`:

```atscript
import { AsPresetEntry } from '@atscript/java/presets'

@db.table 'as_presets'
export interface TablePreset extends AsPresetEntry {}
```

A Java and a TypeScript server can share this table.

## The controller

```java
@RestController
@RequestMapping("/api/presets")
class PresetsController extends AtPresetsController<TablePreset> {
  PresetsController(Database database) {
    super(TablePreset.TYPE, database);
  }
}
```

| Override | Says | By default |
| --- | --- | --- |
| `currentUser()` | the user's id, or null for nobody (answered with 401) | the name Spring Security has |
| `presetLimit(app, tableKey, user)` | how many presets a user may have for a table | 10 |
| `canPublish(app, tableKey, user)` | whether the user may share presets with everyone | yes |
| `userLabel(user)` | the name others see on shared presets | null: they see what `currentUser` gives |

The id of a user is stored with the presets, so it must not change, and must never go to someone else.

Presets belong to a user. In an app without Spring Security nobody is signed in, and every request is answered with 401. While you try it out, return a fixed name:

```java
@Override
protected String currentUser() {
  return "guest";
}
```

## In the browser

```vue
<AsTableRoot url="/api/customers" :preset="{ url: '/api/presets', app: 'crm', tableKey: 'customers' }">
  <AsPresetPicker />
  <AsTable />
</AsTableRoot>
```

## What users may do

- They see their own rows and the presets others shared, and change only their own. Someone else's preset is answered with 404.
- `rules()` cannot be overridden here. With [role-based access control](/access/) a role has to allow the model first: `.allow("TablePreset", "*")`. Users then still get only their own rows and shared presets.
- A query has to name `app` and `tableKey`; without them the answer is 400 `missing_scope`.

## See also

- [Tiles, Charts and Totals](/tables/totals)
- [Table controllers](/tables/controllers)
- [Setup](/guide/setup)
