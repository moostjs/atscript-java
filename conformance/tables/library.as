@db.table 'authors'
@db.depth.limit 3
export interface Author {
    @meta.id
    @db.default.increment
    id: number.int
    name: string
    @db.column 'country_code'
    @normalize.uppercase
    country?: string
    address?: { city: string, street?: string }
    @db.json
    profile?: { site?: string }
    @db.writeOnly
    pin?: string
    @db.rel.FK 'mentor'
    @db.rel.onDelete 'setNull'
    mentorId?: Author.id
    @db.rel.to 'mentor'
    @db.rel.filterable
    mentor?: Author
    @db.rel.from 'mentor'
    @db.rel.filterable
    students?: Author[]
    @db.rel.from 'author'
    @db.rel.filterable
    books?: Book[]
    @db.rel.from 'editor'
    @db.rel.filter `Book.stock > 0 and Book.title != ''`
    @db.rel.filterable
    edited?: Book[]
}

@db.table 'books'
@db.schema 'library'
@db.depth.limit 2
@db.http.offline 'all'
export interface Book {
    @meta.id
    @db.default.uuid
    id: string.uuid
    title: string
    @db.column 'on_stock'
    stock: number.int
    @db.column.precision 10, 2
    price?: decimal
    released?: boolean
    @db.rel.FK 'author'
    @db.column 'author_id'
    authorId: Author.id
    @db.rel.to 'author'
    @db.rel.filterable
    author?: Author
    @db.rel.FK 'editor'
    editorId?: Author.id
    @db.rel.to 'editor'
    @db.rel.filter `Author.country = 'nl'`
    editor?: Author
    @db.rel.via BookTag
    @db.rel.filterable
    tags?: Tag[]
    @db.rel.via BookTag
    @db.rel.filter `BookTag.rank <= 1 and Tag.label != 'hidden'`
    @db.rel.filterable
    topTags?: Tag[]
    @db.rel.from
    copies?: Copy[]
}

@db.table 'tags'
@db.depth.limit 1
@db.http.offline
export interface Tag {
    @meta.id
    code: string
    label: string
    @db.rel.via BookTag
    books?: Book[]
}

@db.table 'book_tags'
export interface BookTag {
    @meta.id
    @db.default.increment
    id: number.int
    @db.rel.FK
    @db.column 'book_id'
    bookId: Book.id
    @db.rel.FK
    tagCode: Tag.code
    rank: number.int
}

@db.table 'shelves'
@db.depth.limit 2
@db.table.filterable 'manual'
@db.table.sortable 'manual'
export interface Shelf {
    @meta.id
    room: string
    @meta.id
    place: number.int
    @db.column.filterable
    label?: string
    size?: number
    @db.rel.from 'shelf'
    @db.rel.filterable
    copies?: Copy[]
}

@db.table 'copies'
@db.depth.limit 1
@db.http.offline
export interface Copy {
    @meta.id
    @db.default.increment
    id: long
    @db.rel.FK
    bookId: Book.id
    @db.rel.to
    book?: Book
    @db.rel.FK 'shelf'
    room?: Shelf.room
    @db.rel.FK 'shelf'
    place?: Shelf.place
    @db.rel.to 'shelf'
    @db.rel.filterable
    shelf?: Shelf
    state: { worn: boolean, note?: string }
}
