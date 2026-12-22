@db.table 'sales'
export interface Sale {
    @meta.id
    @db.default.increment
    id: number.int
    @db.column.dimension
    region: string
    @db.column 'channel_name'
    @db.column.dimension
    @db.sort.nulls 'last'
    channel?: 'web' | 'shop'
    @db.column.dimension
    currency: string
    @db.column.dimension
    soldAt: number.timestamp
    @db.column.dimension
    paid?: boolean
    @db.column.measure
    @db.amount.currency.ref 'currency'
    amount: decimal
    @db.column.measure
    quantity: number.int
    @db.column.measure
    weight?: number
    @db.column.measure
    points: long
    details: {
        @db.column.dimension
        kind: string
        @db.column.measure
        parts?: number.int.int16
        note?: string
    }
    remark?: string
}
