---
outline: deep
description: "KPI tiles, charts and tables with groups and totals in the browser, with the numbers from a Spring Boot app: mark the fields in the model, and the table controller does the rest."
---

# Tiles, Charts and Totals

The browser components of Atscript UI show a table's numbers as tiles, as charts, and as groups with totals that open level by level. The database adds up. A [table controller](/tables/controllers) in Java answers their requests at the address it has already: you write no endpoint and no query. You only say in the model which fields count.

## Mark the fields

```atscript
// src/main/atscript/sale.as
@meta.label 'Sales'
@db.table 'sales'
export interface Sale {
    @meta.id
    @db.default.increment
    id: number.int

    @meta.label 'Country'
    @db.column.dimension
    country: string

    @meta.label 'Channel'
    @db.column.dimension
    channel: 'store' | 'web'

    @meta.label 'Sold at'
    @db.column.dimension
    soldAt: number.timestamp

    @meta.label 'Revenue'
    @db.amount.currency 'EUR'
    @db.column.precision 10, 2
    @db.column.measure
    revenue: decimal
}
```

| Annotation | Says |
| --- | --- |
| `@db.column.dimension` | rows can be grouped by this field, a `number.timestamp` by hour, day, week, month, quarter or year |
| `@db.column.measure` | this field can be added up |

Without a mark, the browser offers nothing to group by or to add up. **The first mark counts for the whole table**: the server then refuses to group by a field without `@db.column.dimension`, or to add one up without `@db.column.measure`, also for requests you write by hand. A filter that lists the values of a field uses groups as well, so mark that field too.

The controller is the usual one:

```java
@RestController
@RequestMapping("/api/sales")
class SaleController extends AtReadOnlyTableController<Sale> {
  SaleController(Database database) {
    super(Sale.TYPE, database);
  }
}
```

## The page

With Vue. In React the components have the same names, in `@atscript/react-table`:

```vue
<script setup lang="ts">
import { AsAnalyticalTable, AsChart, AsFilters, AsKpis, AsTableRoot } from '@atscript/vue-table'
</script>

<template>
  <AsTableRoot
    url="/api/sales"
    :grouping="{ by: ['country', 'channel', 'soldAt'] }"
    :filters="{ soldAt: [{ type: 'eq', value: ['year'] }] }"
    :filter-fields="['soldAt', 'country', 'channel']"
    :query-rows="false"
  >
    <AsFilters />
    <AsKpis compare="year" :tiles="[{ total: 'revenue', better: 'more' }]" />
    <AsChart by="soldAt" total="revenue" />
    <AsChart by="country" total="revenue" />
    <AsAnalyticalTable label="Sales by group" />
  </AsTableRoot>
</template>
```

All parts follow the same filters. What each one can do is described with the components: [tiles](https://ui.atscript.dev/tables/kpis), [charts](https://ui.atscript.dev/tables/charts), [groups and totals](https://ui.atscript.dev/tables/totals), [export to Excel](https://ui.atscript.dev/tables/export#excel).

Users can save their groups as a view: see [Saved Table Presets](/tables/presets). With saved views, the view "Standard" says how the page starts, not `:filters` and `:filter-fields`: [give your own](https://ui.atscript.dev/tables/presets).

## What to know

- **Totals keep to the rights of the user.** Only rows the user may see are added up, and a hidden field has no tile, no chart and no group. This holds for [roles](/access/roles#scopes) and for [rules written by hand](/access/rules).
- **To refuse totals to a role**, use `Scope.ALL.refuse("groupBy")`. `.groupsBy("country")` leaves only these fields to group by.
- **Fields of another table cannot make groups.** Join the tables in a [view](https://db.atscript.dev/views/joins), mark the fields there, and serve the view with `AtReadOnlyTableController`.
- **Amounts in several currencies are never added up.** Name the field with the currency, by `@db.amount.currency.ref 'currency'`, and mark that field with `@db.column.dimension`: each currency then has its own line. See [Requests and Answers](/tables/requests#totals).
- **Months begin in the time zone of the browser.** MySQL, MariaDB and SQL Server need a look at [Databases](/tables/databases) for this.

## See also

- [Requests and Answers](/tables/requests#totals): the requests with `$groupBy`, for your own programs
- [Dimensions, Measures and Units](https://db.atscript.dev/api/dimensions)
