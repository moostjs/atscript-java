// A stay is asked for in three steps, and confirmed with the link in an email.
import { AsWfStateRecord } from '@atscript/java/workflow-states'

@db.table 'workflow_states'
export interface WorkflowState extends AsWfStateRecord {
    @meta.id
    @db.default.uuid
    id: string

    // To see which guest a workflow waits for
    @wf.store.fromContext 'email'
    @db.index.plain 'email_idx'
    email?: string
}

@meta.label 'Who is coming?'
@wf.context.pass 'step'
@ui.form.submit.text 'Next'
export interface GuestForm {
    @meta.label 'Name'
    @meta.required 'We need a name'
    name: string

    @meta.label 'Email'
    email: string.email
}

@meta.label 'Which room?'
@wf.context.pass 'step'
@wf.context.pass 'name'
@ui.form.submit.text 'Next'
export interface RoomForm {
    @meta.label 'Nights'
    @expect.int
    @expect.min 1, 'At least one night'
    nights: number

    @meta.label 'Room'
    room: 'garden' | 'street'

    @ui.form.action 'anywhere', 'I do not mind'
    anywhere: ui.action
}

@meta.label 'Shall we book it?'
@wf.context.pass 'step'
@wf.context.pass 'name'
@ui.form.submit.text 'Book it'
export interface ConfirmForm {
    @meta.label 'I pay on arrival'
    @meta.required 'Please accept'
    pays: boolean

    @ui.form.action 'cancel', 'Cancel'
    cancel: ui.action
}
