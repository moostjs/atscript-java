@db.table 'customers'
@meta.label 'Customers'
export interface Customer {
    @meta.id
    @db.default.increment
    id: number.int
    @db.index.unique 'by_email'
    @normalize.lowercase
    email: string.email
    @db.index.plain 'by_name'
    @meta.label 'Name'
    name: string.required
    @db.column 'phone_no'
    phone?: string.phone | null
    level: 'basic' | 'gold'
    active: boolean
    @db.default.now
    createdAt?: number.timestamp
    address?: Address
    billing: {
        @db.column 'vat_no'
        vat?: string
        @db.column.precision 8, 3
        rate: number
    }
    @db.json
    settings: { theme: string, sizes: number[] }
    tags: string[]
    @db.column.precision 12, 2
    balance: decimal
    points: long
    visits?: number.int.int16
    score?: number
    @db.writeOnly
    secret?: string
    @db.writeOnly
    @db.index.unique 'by_token'
    token?: string
}

export interface Address {
    street: string
    city: string
    @db.column 'zip_code'
    zip?: string
    geo?: { lat: number, lon: number }
    spot?: db.geoPoint
}

@db.table 'stock'
@db.schema 'warehouse'
@db.table.filterable 'manual'
@db.table.sortable 'manual'
export interface Stock {
    @meta.id
    warehouse: string
    @meta.id
    sku: string
    @db.column.filterable
    @db.column.sortable
    amount: number.int
    @db.column.sortable
    @db.sort.nulls 'last'
    note?: string
    @db.pg.type 'REAL'
    @db.column.filterable
    ratio?: number
    @db.pg.type 'TEXT'
    @db.json
    extra?: { a?: number, b?: string }
    @db.column.collate 'nocase'
    @db.column.filterable
    label?: string
    @db.column.version
    version: number.int
}

@db.table 'coupons'
@db.table.preferredId.uniqueIndex 'code'
export interface Coupon {
    @meta.id
    @db.default.uuid
    id: string.uuid
    @db.index.unique 'code'
    code: string
    @db.index.unique 'pair'
    left: string
    @db.index.unique 'pair', 'This pair is taken'
    right: number.int
    value: { percent: number } | { amount: decimal, currency: string }
    mixed?: string | number
}
