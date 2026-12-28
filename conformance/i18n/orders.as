@meta.label 'Orders'
@meta.description 'All orders'
@db.table 'tr_orders'
export interface TrOrder {
    @meta.id
    id: number

    @meta.label 'Name'
    @meta.description "The customer's name"
    @meta.required 'Give a name'
    @expect.minLength 2, 'Too short'
    @expect.maxLength 9
    @expect.pattern '^[a-z]+$', 'i', 'Letters only'
    name: string

    @meta.label 'Email'
    @db.index.unique 'email', 'This email is taken'
    email: string.email

    @meta.label 'Size'
    @expect.min 1, 'At least one'
    @expect.max 9
    @expect.int
    size: number

    @meta.label 'Status'
    @ui.hint 'The state'
    @ui.fn.label '(v, d) => d.size > 1 ? "Many" : \'One\' // \'no text\''
    status: 'open' | 'closed'

    @ui.option 'a', 'First'
    @ui.option 'b', 'Second'
    @ui.fn.hint '(v) => `Name` + v.replace(/"x"/g, "Name") + `now ${v ? "Yes" : "No"}`'
    @ui.fn.hint '() => "Size"'
    kind?: string

    @ui.rule '(v) => v > 1 || "Too small"', 'Wrong size'
    @ui.rule '(v) => !!v'
    lines: {
        @meta.label 'Name'
        @expect.min 1, 'At least one'
        count: number
    }[]

    @meta.label 'metadata'
    metadata?: string

    @ui.plain 'Name'
    plain?: string
}

@db.table 'tr_plain'
export interface TrPlain {
    @meta.id
    id: number
    text?: string.uuid
}

@meta.label 'Reason'
export interface TrForm {
    @meta.label 'Reason'
    @meta.required
    @ui.fn.label '() => "Reason"'
    reason: string
}

export interface TrBare {
    note?: string
}
