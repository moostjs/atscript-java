// What an assistant gives to a tool and gets from it
@meta.label 'Find animals'
@meta.description 'Finds the animals of the practice by name.'
export interface FindAnimals {
    @meta.description 'A part of the name is enough'
    @expect.minLength 2
    name: string

    @expect.min 1
    @expect.max 50
    limit?: number.int

    kind?: 'cat' | 'dog'

    // (from and to, in kilograms)
    weight?: [number, number]

    born?: {
        after?: number.timestamp
        before?: number.timestamp
    }
}

export interface FoundAnimal {
    id: long
    name: string
    kind: 'cat' | 'dog'
    owner?: string
    weight?: decimal
}

export interface FoundAnimals {
    rows: FoundAnimal[]
    total: number.int
}
