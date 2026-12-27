@meta.label 'Customers'
@db.table 'customers'
@db.depth.limit 1
@db.index.fulltext.language 'none'
export interface Customer {
    @meta.id
    @db.index.fulltext 'people'
    @db.default.increment
    @meta.label 'No.'
    id: number.int

    @meta.label 'Name'
    @db.index.fulltext 'people', 3
    name: string.required

    @meta.label 'Email'
    @db.index.unique 'email'
    @normalize.lowercase
    email: string.email

    @meta.label 'Level'
    @db.column.dimension
    level: 'basic' | 'silver' | 'gold'

    @meta.label 'Newsletter'
    newsletter: boolean

    address: {
        @meta.label 'City'
        @db.index.fulltext 'people'
        city: string
        @meta.label 'Country'
        @db.column.dimension
        country: string
    }

    @meta.label 'Stays'
    @db.column.measure
    @db.index.plain 'stays'
    stays: number.int

    @meta.label 'Spent'
    @db.amount.currency 'EUR'
    @db.column.measure
    @db.column.precision 10, 2
    spent: decimal

    @meta.label 'Last visit'
    @db.column.dimension
    lastVisit?: number.timestamp

    @db.writeOnly
    note?: string

    @db.rel.from
    @db.rel.filterable
    visits?: Visit[]
}

@meta.label 'Visits'
@db.table 'visits'
export interface Visit {
    @meta.id
    @db.default.increment
    id: number.int

    @db.rel.FK
    @db.index.plain 'customer'
    customerId: Customer.id

    @db.rel.to
    @db.rel.filterable
    customer?: Customer

    room: 'quiet' | 'open' | 'meeting'

    from: number.timestamp

    @expect.min 1
    hours: number.int
}

@meta.label 'Visits'
@db.view 'visit_rows'
@db.view.for Visit
@db.view.joins Customer, `Customer.id = Visit.customerId`, 'left'
@db.view.writable
export interface VisitRow extends Visit {
    @meta.label 'Customer'
    customerName?: Customer.name

    @meta.label 'Until'
    @db.compute.host 'from'
    @db.compute.host 'hours'
    until?: number.timestamp
}

@meta.label 'A note about the customer'
export interface CustomerNote {
    @meta.label 'Note'
    @expect.minLength 3, 'Say a little more'
    text: string
}
