# tiles, charts and totals

`<AsKpis>`, `<AsChart>` and `<AsAnalyticalTable>` of `@atscript/vue-table` or `@atscript/react-table` work on any table controller. Write no endpoint and no SQL for them: mark the fields in the model.

```atscript
@db.table 'sales'
export interface Sale {
    @meta.id
    @db.default.increment
    id: number.int
    @db.column.dimension
    country: string
    @db.column.dimension
    soldAt: number.timestamp
    @db.amount.currency 'EUR'
    @db.column.precision 10, 2
    @db.column.measure
    revenue: decimal
}
```

```vue
<AsTableRoot url="/api/sales" :grouping="{ by: ['country', 'soldAt'] }" :query-rows="false">
  <AsKpis :tiles="[{ total: 'revenue', better: 'more' }]" />
  <AsChart by="soldAt" total="revenue" />
  <AsAnalyticalTable label="Sales by group" />
</AsTableRoot>
```

| # | Rule |
| --- | --- |
| 1 | No marks: the components find nothing to group by or add up. |
| 2 | The first mark counts for the whole table: the server refuses `$groupBy` on a field without `@db.column.dimension`, and sums of one without `@db.column.measure`. Mark fields whose values a filter lists, too. |
| 3 | A field of a related table makes no groups. Join in a `@db.view`, mark the fields there, serve it with `AtReadOnlyTableController`. |
| 4 | Totals count only the rows and fields the user may read. Refuse them with `Scope.ALL.refuse("groupBy")`; `.groupsBy("country")` limits the fields. |
| 5 | Several currencies: `@db.amount.currency.ref 'currency'` on the amount, `@db.column.dimension` on `currency`. |
| 6 | With saved views (`:preset`), the view `STANDARD_PRESET_ID` says how the page starts; `:filters` and `:filter-fields` have no effect. In its `content`, `filters` lists fields and `filterOps` has the conditions. |
| 7 | 501 `BUCKET_TZ_UNAVAILABLE`: MySQL and MariaDB need their time zone tables loaded. |

Props of the components: skill `atscript-ui`. See also: https://java.atscript.dev/tables/totals
