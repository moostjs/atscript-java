@db.table 'teams'
export interface Team {
    @meta.id
    id: number.int
    name: string
    @db.rel.from 'team'
    tasks?: Task[]
}

@db.table 'tasks'
export interface Task {
    @meta.id
    @db.default.increment
    id: number.int
    @db.rel.FK 'team'
    teamId: Team.id
    @db.rel.FK 'reviewer'
    @db.rel.onDelete 'setNull'
    reviewTeamId?: Team.id
    @db.rel.to 'team'
    team?: Team
    @db.index.unique 'by_ref', 'There is an order with this reference already'
    @db.writable.create
    @normalize.trim
    @normalize.uppercase
    ref: string
    @db.writable.create
    origin?: { channel: string, note?: string }
    @db.default 'open'
    status: 'open' | 'done'
    @db.default 3
    priority: number.int
    @db.default '0.00'
    @db.column.precision 10, 2
    cost: decimal
    @db.default.now
    createdAt?: number.timestamp.created
    @db.onUpdate.now
    changedAt?: number.timestamp
    @db.onUpdate.inc
    changes: number.int
    @db.column.version
    version: number.int
    @db.column.version.exempt
    @meta.default '0'
    views?: number.int
    @db.writable.update
    closedBy?: string
    @db.ignore
    draft?: string
    @db.patch.strategy 'merge'
    @meta.label 'Plan'
    plan: Plan
    place?: {
        city: string
        floor?: number
        @db.writeOnly
        code: string
    }
    @db.patch.strategy 'merge'
    lines: Line[]
    steps?: Step[]
    @expect.array.uniqueItems
    labels: string[]
    numbers?: number[]
    @db.json
    meta?: {
        @db.default.uuid
        id?: string
        a?: number
        list?: number[]
        [/^x-/]: string
    }
    amount?: { value: number, unit: 'kg' | 'lb' } | null
}

export interface Line {
    @expect.array.key
    sku: string
    @db.default 1
    qty?: number.int
    @normalize.lowercase
    text?: string
    @db.onUpdate.now
    at?: number.timestamp
}

export interface Step {
    @expect.array.key
    key: string
    text: string
    @db.writeOnly
    token?: string
}

// Without a primary key, and every field may be left out
@db.table 'marks'
export interface Mark {
    @db.index.unique 'code'
    code?: string
    @db.default 'none'
    text?: string
    weight?: number
}

// (named, with a label where it is used: its JSON Schema is a reference beside others)
export interface Plan {
    start?: number
    effort: number
    @db.patch.strategy 'merge'
    owner?: {
        name: string
        @normalize.lowercase
        mail?: string
    }
    @db.column.version.exempt
    @meta.default 'None yet'
    note?: string
}
