@db.table 'places'
@db.http.offline 'all'
export interface Place {
    @meta.id
    @db.default.increment
    id: number.int
    name: string
    @db.column 'at_point'
    @db.index.geo 'spot'
    at: db.geoPoint
    @db.index.geo 'gate'
    gate?: db.geoPoint
    area?: {
        center?: db.geoPoint
        size?: number
    }
    // (no index)
    exit?: db.geoPoint
    @db.rel.FK
    partOf?: Place.id
    @db.rel.to
    @db.rel.filterable
    whole?: Place
    @db.rel.from
    @db.rel.filterable
    parts?: Place[]
}
