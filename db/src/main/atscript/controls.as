// The controls each read endpoint takes. `node conformance/db.ts` compiles them into the resources.

export interface QueryControls {
    @expect.max 9007199254740991
    $skip?: number.int.positive
    @expect.max 9007199254740991
    $limit?: number.int.positive
    $count?: boolean
    $sort?: SortControl
    $nulls?: NullsControl
    $select?: SelectControl | string[]
    $search?: string
    $index?: string
    $fuzzy?: string
    $vector?: string
    $threshold?: string
    $rank?: boolean
    $snippet?: string
    $with?: Relation[]
    $actions?: boolean
}

export interface PagesControls {
    @expect.pattern "^\d+$", "u", "Expected positive number"
    $page?: string
    @expect.pattern "^\d+$", "u", "Expected positive number"
    $size?: string
    $sort?: SortControl
    $nulls?: NullsControl
    $select?: SelectControl | string[]
    $search?: string
    $index?: string
    $fuzzy?: string
    $vector?: string
    $threshold?: string
    $rank?: boolean
    $snippet?: string
    $with?: Relation[]
    $actions?: boolean
}

export interface GeoControls {
    $center?: string | string[] | number[]
    $maxDistance?: number
    $minDistance?: number
    $index?: string
    $select?: SelectControl | string[]
    @expect.max 9007199254740991
    $skip?: number.int.positive
    @expect.max 9007199254740991
    $limit?: number.int.positive
    @expect.pattern "^\d+$", "u", "Expected positive number"
    $page?: string
    @expect.pattern "^\d+$", "u", "Expected positive number"
    $size?: string
    $with?: Relation[]
    $actions?: boolean
}

export interface OneControls {
    $select?: SelectControl | string[]
    $with?: Relation[]
    $actions?: boolean
}

interface Relation {
    name: string
    filter?: RelationFilter
    controls?: RelationControls
}

interface RelationControls {
    @expect.max 9007199254740991
    $skip?: number.int.positive
    @expect.max 9007199254740991
    $limit?: number.int.positive
    $sort?: SortControl
    $nulls?: NullsControl
    $select?: SelectControl | string[]
    $with?: Relation[]
}

interface RelationFilter {
    [*]: string | number | boolean | null | RelationFilter | (string | number | boolean | null | RelationFilter)[]
}

interface SortControl {
    [*]: 1 | -1
}

interface NullsControl {
    [*]: 'first' | 'last'
}

interface SelectControl {
    [*]: 1 | 0
}
