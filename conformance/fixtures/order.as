@meta.description 'A customer order'
export interface Order {
    @meta.id
    id: string.uuid
    @meta.label 'Customer email'
    email: string.email
    @expect.minLength 3, 'Too short'
    @expect.maxLength 80
    title: string.required
    @expect.min 1
    quantity: number.int
    price: decimal
    views: long
    status: 'draft' | 'placed' | 'shipped'
    note?: string | null
    payment: CardPayment | BankPayment
    @expect.maxLength 3
    tags: string[]
    shipTo?: Address
    agreed: boolean.required
}

export interface Address {
    @meta.label 'City'
    city: string
    zip?: string
}

export interface CardPayment {
    kind: 'card'
    @expect.pattern '^[0-9]{4}$', '', 'Last 4 digits'
    last4: string
}

export interface BankPayment {
    kind: 'bank'
    @expect.minLength 5
    iban: string
}
