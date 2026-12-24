@db.table 'meters'
@db.depth.limit 2
export interface Meter {
    @meta.id
    id: number.int
    name: string
    @db.rel.from
    @db.rel.filterable
    readings?: Reading[]
}

// Rows with a time: they are inserted and read, and never changed
@db.table 'readings'
@db.depth.limit 1
@db.mongo.timeseries 'minute'
@db.mongo.timeseries.expireAfter 18000, 'day'
export interface Reading {
    at: mongo.timeseries.time
    @db.mongo.timeseries.key
    @db.rel.FK
    meterId: Meter.id
    kind: string
    value: number
    @db.column 'memo'
    note?: string
    @db.rel.to
    @db.rel.filterable
    meter?: Meter
}

@db.view 'meter_days'
@db.view.for Reading
export interface MeterSpan {
    kind: Reading.kind
    @db.agg.min 'at'
    first: Reading.at
    @db.agg.max 'at'
    last: Reading.at
    @db.agg.sum 'value'
    total: number
}
