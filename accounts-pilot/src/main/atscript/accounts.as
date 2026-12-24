import { AoothUserCredentials } from '@aooth/user/atscript-db/model.as'
import { AoothAuthCredential, AoothCredentialMetadataBase } from '@aooth/auth/atscript-db/model.as'
import { AsWfStateRecord } from '@atscript/java/workflow-states'

@db.table 'users'
export interface AppUser extends AoothUserCredentials {
    @db.index.unique 'email_idx'
    @aooth.user.email
    email?: string

    roles?: string[]
}

@db.table 'sessions'
export interface AppSession extends AoothAuthCredential {
    @aooth.auth.metadata
    @db.json
    metadata?: AoothCredentialMetadataBase
}

@db.table 'workflow_states'
export interface WorkflowState extends AsWfStateRecord {
    @meta.id
    @db.default.uuid
    id: string
}
