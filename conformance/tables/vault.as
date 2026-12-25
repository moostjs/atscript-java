@db.table 'vaults'
export interface Vault {
    @meta.id
    @db.default.increment
    id: number.int
    name: string
    @db.encrypted
    @expect.minLength 4
    pin?: string
    @db.encrypted
    limit: number
    @db.encrypted
    sum?: decimal
    @db.encrypted
    count?: long
    @db.encrypted
    open?: boolean
    @db.encrypted
    @normalize.trim
    @normalize.lowercase
    mail?: string.email
    @db.encrypted
    card?: {
        number: string
        until?: string
        limits: number[]
    }
    @db.encrypted
    codes: string[]
    contact: {
        @db.encrypted
        phone?: string
        city?: string
    }
    @db.json
    notes?: { text: string }
    @db.encrypted
    @db.writeOnly
    secret?: string
    @db.encrypted
    @db.default 'none'
    state?: string
    @db.encrypted
    @db.default.uuid
    key?: string
    @db.default.now
    since?: string
    @db.rel.FK
    partOf?: Vault.id
    @db.rel.to
    @db.rel.filterable
    whole?: Vault
    @db.rel.from
    @db.rel.filterable
    parts?: Vault[]
}
