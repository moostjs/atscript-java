@db.table 'memos'
export interface Memo {
    @meta.id
    @db.default.increment
    id: number.int
    @db.index.fulltext 'words'
    text: string
    @db.search.vector 3, 'cosine', 'meaning'
    meaning: db.vector
    @db.search.vector 3, 'euclidean', 'mood'
    @db.search.vector.threshold 0.4
    mood?: db.vector
    @db.search.vector 3, 'dotProduct'
    topic?: db.vector
    @db.column 'about_vector'
    @db.search.vector 3, 'cosine', 'about'
    about?: db.vector
    stars?: number
    @db.rel.FK
    replyTo?: Memo.id
    @db.rel.to
    @db.rel.filterable
    first?: Memo
}
