// Numbers with limits, which the operators of a patch have to keep
@db.table 'tanks'
export interface Tank {
    @meta.id
    id: number.int

    @db.index.unique 'tank_code'
    code: string.required

    group: string

    @expect.min 0
    @expect.max 40
    hours: number.int

    free: number.int

    @expect.max 1
    share?: number

    @expect.exclusiveMin 0
    @expect.exclusiveMax 10
    open?: number

    @db.column 'small_no'
    small?: number.int.int16

    @expect.max 50, 'At most fifty'
    maybe?: number.int

    @db.patch.strategy 'merge'
    stats?: {
        @expect.min 0
        stock: number.int
        note?: string
    }

    tags: string[]

    @db.column.version
    version: number.int
}

@db.table 'crews'
@db.depth.limit 2
export interface Crew {
    @meta.id
    id: number.int
    @expect.max 10
    size: number.int
    @db.rel.from
    hands?: Hand[]
}

@db.table 'hands'
@db.depth.limit 2
export interface Hand {
    @meta.id
    id: number.int
    @expect.max 40
    hours: number.int
    // (no client reads it: whether an operator is refused would tell the number)
    @db.writeOnly
    @expect.max 9999
    pin?: number.int
    // (this one has no limit)
    @db.writeOnly
    tries?: number.int
    @db.rel.FK
    crewId: Crew.id
    @db.rel.to
    crew?: Crew
}
