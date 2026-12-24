// The rows of workflows that wait, as the store of `@atscript/moost-wf` keeps them (the recorder in
// conformance/workflows.ts compares the two). An app makes its table of it:
//
//     import { AsWfStateRecord } from '@atscript/java/workflow-states'
//
//     @db.table 'workflow_states'
//     export interface WorkflowState extends AsWfStateRecord {
//         @meta.id
//         @db.default.uuid
//         id: string
//     }

export type JsonValue = string | number | boolean | null | JsonValue[] | { [/^.+$/]: JsonValue }

export interface AsWfStateRecord {
    // (a hash of the token)
    @db.index.unique 'handle_idx'
    @expect.maxLength 256
    handle: string

    @db.index.plain 'schema_idx'
    @expect.maxLength 256
    schemaId: string

    @db.json
    state: {
        context: JsonValue
        indexes: number[]
        meta?: { [/^.+$/]: JsonValue }
    }

    @db.index.plain 'expires_idx'
    expiresAt?: number.timestamp

    @db.default.now
    @db.index.plain 'updated_idx'
    updatedAt: number.timestamp

    createdAt: number.timestamp

    @expect.maxLength 128
    createdBy?: string

    @expect.maxLength 128
    lastUpdatedBy?: string
}
