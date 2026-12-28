// Rows written together with the rows they are related to

@db.table 'clients'
@db.depth.limit 2
export interface Client {
    @meta.id
    @db.default.increment
    id: number.int
    @db.index.unique 'code', 'There is a client with this code already'
    @normalize.uppercase
    code: string
    name: string
    @db.rel.from 'client'
    projects?: Project[]
}

@db.table 'people'
@db.depth.limit 3
export interface Person {
    @meta.id
    @db.column.collate 'nocase'
    nick: string
    @normalize.trim
    name: string
    @db.default 'guest'
    role: string
    @db.patch.strategy 'merge'
    contact?: {
        @normalize.lowercase
        mail?: string
        phone?: string
    }
    @db.rel.via Membership
    projects?: Project[]
    @db.rel.from 'person'
    memberships?: Membership[]
}

@db.table 'projects'
@db.depth.limit 4
export interface Project {
    @meta.id
    @db.default.increment
    id: number.int
    @db.index.unique 'slug'
    @normalize.lowercase
    slug: string
    title: string
    @db.column.version
    version: number.int
    @db.onUpdate.now
    changedAt?: number.timestamp
    @db.rel.FK 'lead'
    @db.writable.create
    leadNick?: Person.nick
    @db.rel.to 'lead'
    lead?: Person
    @db.rel.FK 'client'
    @db.column 'client_code'
    clientCode: Client.code
    @db.rel.to 'client'
    client?: Client
    @db.rel.FK 'parent'
    @db.rel.onDelete 'cascade'
    parentId?: Project.id
    @db.rel.to 'parent'
    parent?: Project
    @db.rel.from 'parent'
    parts?: Project[]
    @db.rel.from 'project'
    stages?: Stage[]
    @db.rel.from 'project'
    remarks?: Remark[]
    @db.rel.from 'project'
    reviews?: Review[]
    @db.rel.via Membership
    people?: Person[]
}

@db.table 'memberships'
export interface Membership {
    @meta.id
    @db.rel.FK 'project'
    projectId: Project.id
    @meta.id
    @db.rel.FK 'person'
    personNick: Person.nick
    @db.default 'member'
    as: string
    @db.rel.to 'person'
    person?: Person
}

@db.table 'stages'
@db.depth.limit 1
export interface Stage {
    @meta.id
    @db.default.uuid
    id: string.uuid
    @db.index.unique 'place'
    place: number.int
    label: string
    @db.column.version
    version: number.int
    tasks: string[]
    @db.patch.strategy 'merge'
    plan?: { from?: number, to?: number }
    limits?: {
        hours: number
        @db.writeOnly
        code: string
    }
    @db.rel.FK 'project'
    @db.rel.onDelete 'cascade'
    projectId: Project.id
    @db.rel.to 'project'
    project?: Project
    @db.rel.from
    checks?: Check[]
}

@db.table 'checks'
export interface Check {
    @meta.id
    stageId: Stage.id
    @meta.id
    no: number.int
    @db.rel.FK
    @db.rel.onDelete 'cascade'
    ofStage: Stage.id
    done: boolean
    @db.json
    data?: { a: number }
}

// Without a primary key
@db.table 'remarks'
export interface Remark {
    text: string
    @db.rel.FK 'project'
    projectId?: Project.id
}

// Says which project it is about once there is one
@db.table 'reviews'
export interface Review {
    @meta.id
    @db.default.increment
    id: number.int
    mark: number.int
    @db.rel.FK 'project'
    @db.writable.update
    projectId?: Project.id
    @db.rel.to 'project'
    project?: Project
}
