export interface Circle { kind: 'circle', radius: number.positive }
export interface Square { kind: 'square', side: number, corner?: Shape }
export interface Group { kind: 'group', items: Shape[], label?: string | null }
export type Shape = Circle | Square | Group

export interface Leaf { value: number }
export interface Branch { left: Tree, right?: Tree }
export type Tree = Leaf | Branch

export interface Unions {
    shape: Shape
    tree?: Tree
    maybe?: Leaf | null
    list?: Leaf[] | null
    either?: string | Leaf | number[]
    @expect.min 1
    count?: number | null
    code?: 1 | 2 | 'x'
    ambiguous?: { a: 'x', b: 'y' } | { a: 'z', b: 'w' }
    @expect.message 'Pick a shape'
    told?: Circle | Square
}
