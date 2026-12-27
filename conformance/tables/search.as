@db.table 'articles'
@db.index.fulltext.language 'dutch', 'notes'
@db.index.fulltext.match 'any', 'notes'
@db.index.fulltext.match 'all', 'summary'
@db.http.offline 'all'
export interface Article {
    @meta.id
    @db.default.increment
    id: number.int
    @db.index.fulltext 'numbers'
    @db.index.unique
    serial: number.int
    @db.column 'headline'
    @db.index.fulltext 'main', 5
    title: string
    @db.index.fulltext 'main', 2
    intro?: string
    @db.index.fulltext 'main'
    body?: string | null
    @db.index.fulltext 'main'
    @db.index.plain
    refNo: number.int
    @db.index.fulltext 'main'
    @db.index.plain
    @db.column.searchable 'prefix'
    @expect.min 10000
    @expect.max 39999
    code?: number.int
    about: {
        @db.index.fulltext 'notes'
        note?: string
        @db.index.fulltext 'summary'
        summary: string
    }
    level: 'draft' | 'final'
    @db.rel.FK
    writerId?: Writer.id
    @db.rel.to
    writer?: Writer
}

@db.table 'writers'
@db.http.offline 'all'
export interface Writer {
    @meta.id
    id: number.int
    @db.column.searchable
    name: string
    @db.column 'nick_name'
    @db.column.searchable
    nick?: string
    @db.column.searchable
    number: number.int
    @db.column.searchable 'prefix'
    badge?: number.int.int16
    home?: {
        @db.column.searchable
        city: string
    }
    @db.column.searchable
    level: 'junior' | 'senior'
    @db.writeOnly
    secret?: string
    @db.rel.from
    articles: Article[]
}

@db.table 'badges'
export interface Badge {
    @meta.id
    @db.column.searchable 'prefix'
    id: number.int
    label: string
}
