// Values to choose from that are in no table.
export interface Status {
    @meta.id
    id: string

    @meta.label 'Name'
    label: string

    note?: string

    rank?: number

    active: boolean

    tags?: string[]

    rate?: decimal

    size?: long

    look?: {
        icon: string
    }
}

@db.http.offline 'all'
export interface Level {
    @meta.id
    id: number.int

    @ui.dict.searchable
    @ui.dict.sortable
    name: string

    @ui.dict.filterable
    group: string
}

export interface Loose {
    name: string
}
