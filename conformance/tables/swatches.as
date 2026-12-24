// Which text is the same as which is said of each field
@db.table 'swatches'
export interface Swatch {
    @meta.id
    id: number.int
    @db.column.collate 'binary'
    brand: string
    @db.column.collate 'nocase'
    @db.column 'colour'
    color: string
    @db.column.collate 'unicode'
    shade?: string
    size: string
}

@db.view 'swatch_rows'
@db.view.for Swatch
export interface SwatchRow {
    id: Swatch.id
    brand: Swatch.brand
    color: Swatch.color
    shade?: Swatch.shade
}
