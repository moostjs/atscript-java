import { LoginCredentialsForm, SignupForm } from '@aooth/auth-moost/atscript/models.as'
import { AoothUserCredentials } from '@aooth/user/atscript-db/model.as'
import { AoothAuthCredential, AoothCredentialMetadataBase } from '@aooth/auth/atscript-db/model.as'
import { AsWfStateRecord } from '@atscript/java/workflow-states.as'

@db.table 'users'
export interface AppUser extends AoothUserCredentials {
    @db.index.unique 'email_idx'
    @aooth.user.email
    email?: string

    @db.index.unique 'phone_idx'
    @aooth.user.phone
    phone?: string

    roles?: string[]
}

@db.table 'sessions'
export interface AppSession extends AoothAuthCredential {
    @aooth.auth.metadata
    @db.json
    metadata?: AoothCredentialMetadataBase
}

@db.table 'workflow_states'
export interface AppState extends AsWfStateRecord {
    @meta.id
    @db.default.uuid
    id: string
}

// (brings the forms of the package into the graph)
export interface OwnLoginForm extends LoginCredentialsForm {
    @meta.label 'Company code'
    company?: string
}

export interface OwnSignUpForm extends SignupForm {
    username?: string
    company?: string
}
