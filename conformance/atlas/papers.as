// What only MongoDB with Atlas Search has
@db.table 'papers'
@db.mongo.search.static 'lucene.standard', 0, 'main'
@db.mongo.search.static 'lucene.english', 1, 'loose', 'text'
@db.mongo.search.static 'lucene.standard', 0, 'names', 'autocomplete'
export interface Paper {
    @meta.id
    id: number.int
    @db.mongo.search.text 'lucene.standard', 'main'
    @db.mongo.search.text 'lucene.english', 'loose'
    @db.mongo.search.autocomplete 'names'
    title: string
    @db.mongo.search.text 'lucene.standard', 'main'
    intro?: string
    @db.column 'content'
    @db.mongo.search.text 'lucene.standard', 'main'
    @db.mongo.search.text 'lucene.english', 'loose'
    body?: string | null
    about: {
        @db.mongo.search.text 'lucene.standard', 'main'
        note?: string
        @db.mongo.search.autocomplete 'main'
        @db.mongo.search.autocomplete 'names'
        summary: string
    }
    @db.column 'pieces'
    parts?: {
        @db.mongo.search.text 'lucene.standard', 'main'
        @db.mongo.search.autocomplete 'names'
        name: string
        lines: {
            @db.mongo.search.autocomplete 'main'
            word: string
        }[]
    }[]
    @db.mongo.search.text 'lucene.english', 'loose'
    tags?: string[]
    @db.index.fulltext 'numbers'
    @db.index.plain
    refNo: number.int
    @db.column 'code_number'
    @db.index.fulltext 'numbers'
    @db.index.plain
    @db.column.searchable 'prefix'
    @expect.min 10000
    @expect.max 39999
    code?: number.int
    level: 'draft' | 'final'
    @db.column.collate 'nocase'
    color?: string
    @db.rel.FK
    partOf?: Paper.id
    @db.rel.to
    @db.rel.filterable
    whole?: Paper
}

// (an index without a name beside one of MongoDB itself)
@db.table 'cards'
export interface Card {
    @meta.id
    id: number.int
    @db.mongo.search.text
    title: string
    @db.mongo.search.autocomplete
    note?: string
    @db.index.fulltext 'words'
    body?: string
    @db.column.collate 'nocase'
    color?: string
    stars: number
}

@db.table 'boards'
@db.mongo.search.dynamic 'lucene.standard', 1
export interface Board {
    @meta.id
    id: number.int
    title: string
    @db.column 'remark'
    note?: string
    about?: { text?: string }
    parts?: { name: string }[]
    @db.index.fulltext 'numbers'
    @db.index.plain
    stars: number.int
}

// (nobody may search what is never read back)
@db.table 'seals'
@db.mongo.search.dynamic
@db.mongo.search.static 'lucene.standard', 0, 'open'
@db.mongo.search.static 'lucene.standard', 0, 'closed'
export interface Seal {
    @meta.id
    id: number.int
    @db.mongo.search.text 'lucene.standard', 'open'
    title: string
    @db.writeOnly
    @db.mongo.search.text 'lucene.standard', 'closed'
    secret?: string
}

@db.table 'ideas'
export interface Idea {
    @meta.id
    id: number.int
    text: string
    @db.search.vector 3, 'cosine', 'meaning'
    @db.search.vector.threshold 0.97
    meaning: db.vector
    @db.search.vector 3, 'euclidean', 'mood'
    @db.search.vector.threshold 0.02
    mood?: db.vector
    @db.column 'topic_vector'
    @db.search.vector 3, 'dotProduct'
    topic?: db.vector
    @db.search.filter 'meaning'
    @db.search.filter 'mood'
    level: 'draft' | 'final'
    @db.column 'star_count'
    @db.search.filter 'meaning'
    stars?: number
    @db.search.filter 'meaning'
    @db.column.collate 'nocase'
    color?: string
    @db.search.filter 'meaning'
    open?: boolean
    @db.search.filter 'mood'
    price?: decimal
    @db.rel.FK
    replyTo?: Idea.id
    @db.rel.to
    @db.rel.filterable
    first?: Idea
}
