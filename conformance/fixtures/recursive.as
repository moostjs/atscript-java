export type Json = string | number | boolean | null | Json[] | { [*]: Json }
export type Nested = Nested[]
export interface Recursive {
    json?: Json
    nested?: Nested
    children: Recursive[]
    parent?: Recursive | null
    inline?: { again?: Recursive.inline, all?: Recursive.children }
}

// Unions of the types around them
export interface Category { name: string, parent?: Category | Root }
export interface Root { title: string, first?: Category | Extra }
export interface Extra { note: string, up?: Root | Extra }
export interface Grid { cells: { v: number }[][], byName?: { [*]: { [*]: number[] } } }
