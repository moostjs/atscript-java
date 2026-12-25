@db.table 'accounts'
@db.depth.limit 2
export interface Account {
    @meta.id
    id: number.int
    name: string
    @db.rel.from
    @db.rel.filterable
    entries?: Entry[]
    @db.rel.via AccountStamp
    @db.rel.filterable
    stamps?: Stamp[]
}

@db.table 'stamps'
@db.depth.limit 1
export interface Stamp {
    @meta.id
    id: number.int
    text: string
    @db.rel.via AccountStamp
    accounts?: Account[]
}

// Rows that are inserted and read, and never changed or removed
@db.table 'entries'
@db.table.appendOnly
@db.depth.limit 1
export interface Entry {
    @meta.id
    id: number.int
    @db.rel.FK
    @db.rel.onDelete 'restrict'
    accountId: Account.id
    @db.rel.to
    @db.rel.filterable
    account?: Account
    @db.index.unique 'entry_ref'
    ref: string
    amount: decimal
    note?: string
}

@db.table 'account_stamps'
@db.table.appendOnly
export interface AccountStamp {
    @db.rel.FK
    @meta.id
    accountId: Account.id
    @db.rel.FK
    @meta.id
    stampId: Stamp.id
}
