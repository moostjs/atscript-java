export interface Line {
    @expect.array.key
    sku: string
    @expect.array.key
    region: string
    amount?: number
}

export interface Structures {
    @expect.array.uniqueItems
    set?: string[]
    @expect.array.uniqueItems 'Listed twice'
    lines?: Line[]
    @expect.array.uniqueItems
    objects?: { a?: number, b?: number }[]
    @expect.minLength 1
    @expect.maxLength 2
    few?: number[]
    pair?: [string, number]
    nested?: { deep: { deeper: { value: number } } }
    @expect.minKeys 1
    @expect.maxKeys 2
    counted?: { [/^[a-c]+$/i]: number }
    grid?: number[][]
}

export interface Headers {
    name: string
    [/^x-/]: string
    [/^on[A-Z_]/i]: boolean | null
}

export interface Dictionary {
    [*]: { value: number, note?: string }
}

export interface IntegerKeys {
    '10': string
    '2': number
    b?: string
}

export type Tags = string[]
export type Id = string.uuid | number.int
