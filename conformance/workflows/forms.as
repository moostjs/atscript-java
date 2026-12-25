// The forms of the workflows conformance/workflows.ts records.
import { AsWfStateRecord } from '@atscript/java/workflow-states'

@meta.label 'Your name'
@wf.context.pass 'note'
@wf.context.pass 'n'
@wf.context.pass 'missing'
@ui.form.submit.text 'Go on'
export interface NameForm {
    @meta.label 'Name'
    @normalize.trim
    @expect.minLength 3, 'At least three characters'
    @expect.maxLength 10
    name: string

    @expect.int 'Whole ones only'
    count?: number
}

@wf.context.pass 'NameForm'
@ui.form.submit.hidden
export interface ActionForm {
    @meta.required 'Code is required'
    code: string

    email?: string.email

    address: {
        city: string
        zip?: string

        @ui.form.action 'lookup', 'Find it'
        lookup: ui.action
    }

    @ui.form.action 'resend', 'Resend the code'
    resend: ui.action

    @ui.form.action 'skip'
    skip: ui.action

    rows?: {
        cell: string

        @ui.form.action 'row', 'Row'
        row: ui.action
    }[]
}

export interface DraftForm {
    @meta.label 'Title'
    @expect.minLength 2
    title: string

    @expect.min 1
    pages: number

    mail: string.email

    size: 's' | 'm'

    price: decimal

    @expect.minLength 2
    nick: string | null

    @meta.required 'Accept them'
    terms: boolean

    @expect.minLength 1
    guests: {
        @meta.required 'Name the guest'
        name: string
        age: number
    }[]

    spot: [number, number]

    contact: {
        @expect.minLength 3, 'Too short'
        phone: string

        @ui.form.action 'call', 'Call'
        call: ui.action
    } | string

    @wf.action.withData 'save'
    save: ui.action

    @ui.form.action 'forget', 'Forget it'
    @wf.action.withData 'forget'
    forget?: string

    @ui.form.action 'cancel', 'Cancel'
    cancel: ui.action
}

@meta.label 'Order'
export interface OrderForm {
    @ui.form.fn.value '(v, data, ctx, entry, t) => t("Say {what}.", { what: data.item })'
    hint: ui.paragraph

    item: 'tea' | 'coffee'

    @meta.label 'Role'
    role: RoleRow.id
}

@meta.label 'Role'
@db.table 'roles'
export interface RoleRow {
    @meta.id
    id: number
    @meta.label 'Name'
    name: string
}

@db.table 'states'
export interface StateRow extends AsWfStateRecord {
    @meta.id
    @db.default.increment
    id: number

    @wf.store.fromContext 'note'
    note?: string

    @wf.store.fromContext 'NameForm.count'
    count?: number

    @wf.store.fromContext 'flag'
    flag?: boolean
}
