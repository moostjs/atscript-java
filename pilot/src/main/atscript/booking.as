@meta.label 'Book a workspace'
export interface Booking {
    @meta.label 'Email'
    @ui.form.placeholder 'you@example.com'
    email: string.email

    @meta.label 'Name'
    @expect.minLength 2, 'Give at least two letters'
    name: string.required

    @meta.label 'Seats'
    @expect.min 1
    @expect.max 12, 'We have twelve seats'
    seats: number.int

    @meta.label 'Room'
    room: 'quiet' | 'open' | 'meeting'

    @meta.label 'Budget'
    budget?: decimal

    @meta.label 'Payment'
    payment: CardPayment | InvoicePayment

    @meta.label 'Guests'
    @expect.maxLength 3
    guests: Guest[]

    @meta.label 'I accept the house rules'
    rules: boolean.required
}

@meta.label 'Card'
export interface CardPayment {
    kind: 'card'
    @meta.label 'Last four digits'
    @expect.pattern '^[0-9]{4}$', '', 'Four digits'
    last4: string
}

@meta.label 'Invoice'
export interface InvoicePayment {
    kind: 'invoice'
    @meta.label 'Company'
    company: string.required
}

export interface Guest {
    @meta.label 'Guest name'
    name: string.required
}
