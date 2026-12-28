// The rows of saved table presets, as `@atscript/moost-ui-presets` stores them (the recorder in
// conformance/presets.ts compares the two). An app makes its table of it:
//
//     import { AsPresetEntry } from '@atscript/java/presets'
//
//     @db.table 'as_presets'
//     export interface TablePreset extends AsPresetEntry {}

@expect.maxLength 64
@expect.minLength 3
type PresetId = string

@expect.maxLength 256
@expect.minLength 1
type FieldPath = string

type PresetAspect = 'columns' | 'filters' | 'filterOps' | 'sorters' | 'itemsPerPage' | 'grouping' | 'charts'

// (a field with its period, or a total: `soldAt:month`, `sum(revenue)`)
@expect.maxLength 272
@expect.minLength 1
type ChartKey = string

type TotalFn = 'sum' | 'avg' | 'min' | 'max' | 'count' | 'countDistinct'

// ({ fn: 'count', field: '*' } is the number of rows)
interface GroupingTotal {
    fn: TotalFn
    field: FieldPath
}

export interface AsPresetEntry {
    @meta.id
    @db.default.uuid
    @expect.maxLength 256
    @expect.minLength 3
    id: string

    @db.index.plain 'preset_scope_idx'
    type: 'preset' | 'userConf' | 'appConf'

    @db.index.plain 'preset_scope_idx'
    @db.index.unique 'preset_public_label_idx'
    @expect.maxLength 128
    @expect.minLength 1
    app: string

    @db.index.plain 'preset_scope_idx'
    @db.index.unique 'preset_public_label_idx'
    @expect.maxLength 64
    @expect.minLength 1
    tableKey?: string

    @db.index.plain 'preset_scope_idx'
    @db.index.plain 'preset_user_idx'
    @expect.maxLength 128
    @expect.minLength 1
    @db.default ''
    user: string

    @expect.maxLength 128
    @expect.minLength 1
    userLabel?: string

    @db.index.plain 'preset_public_idx'
    public?: boolean

    @db.index.plain 'preset_label_idx'
    @expect.maxLength 128
    @expect.minLength 1
    label?: string

    @db.index.unique 'preset_public_label_idx'
    @expect.maxLength 128
    @expect.minLength 1
    publicLabel?: string

    @expect.array.uniqueItems
    aspects?: PresetAspect[]

    @db.json
    data: {
        @expect.maxLength 128
        @expect.minLength 1
        label: string

        content?: {
            columns?: {
                columnNames: FieldPath[]
                columnWidths?: {
                    field: FieldPath

                    @expect.maxLength 32
                    @expect.minLength 1
                    width: string
                }[]
            }
            filters?: FieldPath[]
            filterOps?: {
                field: FieldPath
                conditions: {
                    type: 'eq' | 'ne' | 'gt' | 'gte' | 'lt' | 'lte' | 'contains' | 'starts' | 'ends' | 'bw' | 'null' | 'notNull' | 'regex'
                    value: (string | number | boolean)[]
                }[]
            }[]
            sorters?: {
                field: FieldPath
                direction: 'asc' | 'desc'
            }[]
            itemsPerPage?: number
            grouping?: {
                @expect.maxLength 16
                by: {
                    field: FieldPath
                    period?: 'hour' | 'day' | 'week' | 'month' | 'quarter' | 'year'
                }[]

                @expect.maxLength 128
                totals?: GroupingTotal[]

                sort?: {
                    total?: GroupingTotal
                    direction: 'asc' | 'desc'
                }
            }

            @expect.maxLength 64
            charts?: {
                @expect.maxLength 128
                @expect.minLength 1
                name: string
                by?: ChartKey
                total?: ChartKey
            }[]
        }
    } | {
        defaultPresetId?: PresetId

        favPresetIds?: PresetId[]
    } | {
        appearance?: 'system' | 'light' | 'dark'

        @expect.maxLength 5
        @expect.minLength 2
        language?: string

        @expect.maxLength 64
        @expect.minLength 3
        timezone?: string

        density?: 'compact' | 'cozy' | 'comfortable'

        dateFormat?: 'iso' | 'us' | 'eu'

        firstDayOfWeek?: 0 | 1 | 6

        @expect.maxLength 1024
        customJson?: string
    }

    @db.default.now
    createdAt: number
    updatedAt: number.timestamp.updated
}
