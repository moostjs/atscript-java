@db.table 'parcels'
export interface Parcel {
    @meta.id
    @db.default.increment
    id: number.int
    title: string
    @db.json
    payload: {
        ref: string
        customer: { id: string, vip: boolean, tier?: string }
        total: number
    }
    @db.column.derived
    @db.index.plain 'by_customer'
    customerId: Parcel.payload.customer.id
    @db.column.derived
    vip: Parcel.payload.customer.vip
    @db.column.derived
    tier?: Parcel.payload.customer.tier
    @db.column.derived
    total: Parcel.payload.total
    @db.column.derived
    @db.index.unique 'by_ref'
    ref: Parcel.payload.ref
}

@db.view 'vip_parcels'
@db.view.for Parcel
@db.view.filter `Parcel.vip = true`
export interface VipParcel {
    id: Parcel.id
    customerId: Parcel.customerId
    total: Parcel.total
}

@db.view 'parcel_totals'
@db.view.for Parcel
export interface ParcelTotals {
    customerId: Parcel.customerId
    @db.agg.count
    parcels: number
    @db.agg.sum 'total'
    spent: number
}
