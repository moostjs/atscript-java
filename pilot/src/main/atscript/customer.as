@meta.label 'Customers'
@db.table 'customers'
export interface Customer {
    @meta.id
    @db.default.increment
    @meta.label 'No.'
    id: number.int

    @meta.label 'Name'
    name: string.required

    @meta.label 'Email'
    @db.index.unique 'email'
    @normalize.lowercase
    email: string.email

    @meta.label 'Level'
    level: 'basic' | 'silver' | 'gold'

    @meta.label 'Newsletter'
    newsletter: boolean

    address: {
        @meta.label 'City'
        city: string
        @meta.label 'Country'
        country: string
    }

    @meta.label 'Stays'
    @db.index.plain 'stays'
    stays: number.int

    @meta.label 'Spent'
    @db.column.precision 10, 2
    spent: decimal

    @meta.label 'Last visit'
    lastVisit?: number.timestamp

    @db.writeOnly
    note?: string
}
