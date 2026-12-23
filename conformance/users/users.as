// Users, with their roles in the ways the annotations of ARBAC know.
@db.table 'staff'
@db.table.preferredId.uniqueIndex 'by_email'
export interface Staff {
    @meta.id
    id: number.int
    @db.index.unique 'by_email'
    email: string
    @arbac.role
    roles: string[]
    @arbac.attribute
    team?: string
    @arbac.attribute
    level: number
    note?: string
}

@db.table 'agents'
export interface Agent {
    @meta.id
    id: string
    @arbac.userId
    @db.index.unique
    code: number.int
    @arbac.role
    role?: string
}

@db.table 'members'
export interface Member {
    @meta.id
    id: string
    @arbac.role
    @db.rel.from
    grants?: MemberGrant[]
    @arbac.attribute
    region?: string
}

@db.table 'member_grants'
export interface MemberGrant {
    @meta.id
    no: number.int
    @arbac.userId
    role: string
    @db.writeOnly
    reason: string
    @db.rel.FK
    memberId: Member.id
    @db.rel.to
    member?: Member
}

@db.table 'guests'
export interface Guest {
    @meta.id
    id: string
    name: string
}
