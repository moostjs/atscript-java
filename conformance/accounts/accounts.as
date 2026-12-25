import { AoothUserCredentials } from '@aooth/user/atscript-db/model.as'
import { AoothAuthCredential, AoothCredentialMetadataBase } from '@aooth/auth/atscript-db/model.as'

@db.table 'users'
export interface AppUser extends AoothUserCredentials {
    @db.index.unique 'email_idx'
    @aooth.user.email
    @normalize.trim
    @normalize.lowercase
    email?: string

    @db.index.unique 'phone_idx'
    @aooth.user.phone
    phone?: string

    tenant?: string
}

// (whatever the case it is typed in)
annotate AppUser {
    @normalize.trim
    @normalize.lowercase
    username
}

@db.table 'sessions'
export interface AppSession extends AoothAuthCredential {
    @aooth.auth.metadata
    @db.json
    metadata?: AoothCredentialMetadataBase & { place?: string }

    tenant?: string
}

@db.table 'plain_sessions'
export interface PlainSession extends AoothAuthCredential {}
