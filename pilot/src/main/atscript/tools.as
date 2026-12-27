import { Customer, Visit } from './customer'

@meta.label 'Find customers'
@meta.description 'Finds the customers of one country, those who spent most first.'
export interface FindCustomers {
    @meta.description 'The code of the country, such as NL'
    @expect.minLength 2
    country: string

    @meta.description 'Only customers of this level'
    level?: 'basic' | 'silver' | 'gold'

    @expect.min 1
    @expect.max 50
    limit?: number.int
}

export interface FoundCustomers {
    rows: Customer[]
    total: number.int
}

@meta.label 'Book a visit'
@meta.description 'Books a visit of a customer. Find the customer first, for the number.'
export interface BookVisit {
    @meta.description 'The number of the customer'
    customerId: Customer.id

    room: Visit.room

    @meta.description 'When it starts, in milliseconds since 1970'
    from: number.timestamp

    @expect.min 1
    @expect.max 12
    hours: number.int
}

export interface BookedVisit {
    id: Visit.id
}
