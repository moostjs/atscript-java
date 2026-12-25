// Collections with the key MongoDB makes itself
@db.table 'jots'
@db.mongo.collection
@db.depth.limit 2
export interface Jot {
    @meta.id
    _id: mongo.objectId
    @db.index.unique 'by_slug'
    slug: string
    text?: string
    @db.default 0
    votes: number.int
    parts?: { ref?: mongo.objectId, note: string }
    seen?: mongo.objectId[]
    @db.rel.FK 'parent'
    @db.rel.onDelete 'cascade'
    parentId?: Jot._id
    @db.rel.to 'parent'
    @db.rel.filterable
    parent?: Jot
    @db.rel.from 'parent'
    @db.rel.filterable
    replies?: Jot[]
    @db.rel.via JotLabel
    @db.rel.filterable
    labels?: Label[]
}

@db.table 'labels'
@db.mongo.collection
export interface Label {
    @meta.id
    _id: mongo.objectId
    name: string
    @db.rel.via JotLabel
    jots?: Jot[]
}

@db.table 'jot_labels'
@db.mongo.collection
export interface JotLabel {
    @db.rel.FK
    @db.rel.onDelete 'cascade'
    jotId: Jot._id
    @db.rel.FK
    @db.rel.onDelete 'cascade'
    labelId: Label._id
}

// (its key is a number of the application)
@db.table 'gauges'
@db.mongo.collection
export interface Gauge {
    @meta.id
    _id: number
    name: string
    value?: number
}

// (the oldest rows make room for new ones)
@db.table 'traces'
@db.mongo.collection
@db.mongo.capped 1048576
export interface Trace {
    @meta.id
    @db.default.increment
    id: number.int
    text: string
}
