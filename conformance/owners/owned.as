import { AsPresetEntry } from '@atscript/java/presets'

// Tables whose rows belong to owners, and views of them
@db.table 'tenants'
export interface Tenant {
    @meta.id
    @db.column.collate 'binary'
    id: string
    name: string

    @db.rel.from
    @db.rel.filterable
    customers: Customer[]

    @db.rel.from
    @db.rel.filterable
    invoices: Invoice[]
}

@db.table 'customers'
@db.table.ownedBy 'tenantId'
@db.depth.limit 3
export interface Customer {
    @meta.id
    id: string

    @db.rel.FK
    @db.column 'tenant_id'
    @db.index.unique 'tenant_code'
    tenantId: Tenant.id

    @db.index.unique 'tenant_code', 'This code is taken'
    code: string

    name: string

    @db.column.collate 'nocase'
    alias?: string

    @db.rel.to
    @db.rel.filterable
    tenant?: Tenant

    @db.rel.from
    @db.rel.filterable
    invoices: Invoice[]
}

@db.table 'invoices'
@db.table.ownedBy 'tenantId'
@db.depth.limit 3
export interface Invoice {
    @meta.id
    id: string

    @db.rel.FK
    @db.index.unique 'tenant_number'
    tenantId: Tenant.id

    @db.index.unique 'tenant_number'
    number: number.int

    @db.rel.FK
    customerId?: Customer.id

    state: string
    amount: number

    marks?: string[]

    @db.column.version
    version: number.int

    @db.rel.to
    @db.rel.filterable
    customer?: Customer

    @db.rel.from
    @db.rel.filterable
    lines: Line[]

    @db.rel.via InvoiceTag
    @db.rel.filterable
    tags: Tag[]
}

@db.table 'lines'
@db.table.ownedBy 'tenantId'
export interface Line {
    @meta.id
    id: string

    @db.column.collate 'binary'
    tenantId: string

    @db.rel.FK
    @db.rel.onDelete 'cascade'
    invoiceId: Invoice.id

    amount: number

    @db.rel.to
    @db.rel.filterable
    invoice?: Invoice
}

@db.table 'tags'
@db.table.ownedBy 'tenantId'
export interface Tag {
    @meta.id
    @db.default.uuid
    id: string
    @db.column.collate 'binary'
    tenantId: string
    label: string
}

@db.table 'invoice_tags'
@db.table.ownedBy 'tenantId'
export interface InvoiceTag {
    @meta.id
    @db.default.uuid
    id: string
    @db.column.collate 'binary'
    tenantId: string

    @db.rel.FK
    invoiceId: Invoice.id

    @db.rel.FK
    tagId: Tag.id
}

// An owner of two fields
@db.table 'books'
@db.table.ownedBy 'tenantId'
@db.table.ownedBy 'bookId'
export interface Book {
    @meta.id
    id: string
    @db.column.collate 'binary'
    tenantId: string
    bookId: number.int
    title: string

    @db.rel.FK
    invoiceId?: Invoice.id

    @db.rel.to
    @db.rel.filterable
    invoice?: Invoice
}

// A key that holds the owner, and a foreign key to it
@db.table 'parts'
@db.table.ownedBy 'tenantId'
export interface Part {
    @meta.id
    @db.column.collate 'binary'
    tenantId: string

    @meta.id
    no: number.int

    label: string
}

@db.table 'uses'
@db.table.ownedBy 'tenantId'
export interface Use {
    @meta.id
    id: string

    @db.rel.FK 'part'
    tenantId: Part.tenantId

    @db.rel.FK 'part'
    partNo: Part.no

    @db.rel.to 'part'
    @db.rel.filterable
    part?: Part
}

// Shows the owner under another name
@db.view 'open'
@db.view.for Invoice
@db.view.filter `state = 'open'`
export interface Open {
    @meta.id
    id: Invoice.id
    owner: Invoice.tenantId
    amount: Invoice.amount
}

// Does not show it
@db.view 'amounts'
@db.view.for Invoice
export interface Amounts {
    @meta.id
    id: Invoice.id
    amount: Invoice.amount
}

// Joins an owned table without its owner
@db.view 'loose'
@db.view.for Invoice
@db.view.joins Customer, `Customer.id = customerId`, 'left'
export interface Loose {
    @meta.id
    id: Invoice.id
    tenantId: Invoice.tenantId
    customerName?: Customer.name
}

// … and with it
@db.view 'tied'
@db.view.for Invoice
@db.view.joins Customer, `Customer.id = customerId and Customer.tenantId = Invoice.tenantId`, 'left'
export interface Tied {
    @meta.id
    id: Invoice.id
    tenantId: Invoice.tenantId
    customerName?: Customer.name
}

// Vouches for the owner itself
@db.view 'vouched'
@db.view.for Invoice
@db.view.joins Customer, `Customer.id = customerId`, 'left'
@db.table.ownedBy 'tenantId'
export interface Vouched {
    @meta.id
    id: Invoice.id
    tenantId: Invoice.tenantId
    customerName?: Customer.name
}

// A view over a view
@db.view 'open_big'
@db.view.for Open
@db.view.filter `amount > 100`
export interface OpenBig {
    @meta.id
    id: Open.id
    whose: Open.owner
    amount: Open.amount
}

// Totals per owner
@db.view 'totals'
@db.view.for Invoice
export interface Totals {
    tenantId: Invoice.tenantId
    state: Invoice.state

    @db.agg.sum 'amount'
    total: number
}

// The entry has no owner, a join has one
@db.view 'tenant_invoices'
@db.view.for Tenant
@db.view.joins Invoice, `Invoice.tenantId = Tenant.id`
export interface TenantInvoices {
    id: Tenant.id
    invoiceId: Invoice.id
}

// Has no owner itself, its rows lead to owned ones
@db.table 'notes'
export interface Note {
    @meta.id
    id: string

    text: string

    @db.rel.FK
    invoiceId?: Invoice.id

    @db.rel.to
    @db.rel.filterable
    invoice?: Invoice
}

@db.view 'rows'
@db.view.for Invoice
@db.view.writable
export interface Rows extends Invoice {
    @db.compute `amount / 2`
    half?: number
}

// (its controller is one of its own: it is not in the recording)
@db.table 'owned_presets'
@db.table.ownedBy 'tenantId'
export interface OwnedPreset extends AsPresetEntry {
    @db.column.collate 'binary'
    tenantId: string
}
