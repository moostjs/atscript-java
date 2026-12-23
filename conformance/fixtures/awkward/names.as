// Names Java has other uses for.
export interface String {
    class: string
    'my-key'?: number
    my_key?: number.int
    notify: boolean
    'a"b\c'?: string
    objects?: { a: number }[]
    maps?: { list: { b: string }, values: 'null' | 'New York' | 'new_york' | '1' | '-' }
}

export interface List {
    list?: List
    text: String
    kind: 'list'
    size: 3
    ratio: 0.5
    open: 'yes' | null
    hashCode?: decimal | null
}

@meta.description 'Ends a comment: */ and <b>marks</b> @up'
export interface Object {
    @meta.label 'a */ b'
    items: List[]
    status: Level
    levels?: Level[]
}

export type Level = 'low' | 'high'
export interface Empty {}

export interface Levels {
    level: 'low' | 'high'
    many?: ('x' | 'y')[]
    inside?: { mode: 'on' | 'off' }
}
