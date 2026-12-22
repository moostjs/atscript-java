@db.table 'agents'
export interface Agent {
    @meta.id
    @db.default.increment
    id: number.int
    name: string
    city?: string
}

@db.table 'tickets'
export interface Ticket {
    @meta.id
    @db.default.increment
    id: number.int
    @db.index.unique 'ticket_code'
    code: string
    title: string
    @db.rel.FK
    agentId?: Agent.id
    @db.rel.to
    @db.rel.filterable
    agent?: Agent
    estimate: number
    @db.default 0
    spent: number
    detail: {
        @db.column 'detail_note'
        note?: string
        hours?: number
    }
    @db.json
    items: { sku: string, qty: number }[]
    @db.writeOnly
    secret?: string
    @db.column.version
    version: number.int
}

@db.view 'ticket_rows'
@db.view.for Ticket
@db.view.joins Agent, `Agent.id = Ticket.agentId`, 'left'
@db.view.writable
export interface TicketRow extends Ticket {
    @meta.label 'Agent'
    agentName?: Agent.name
    @db.compute `estimate - spent`
    remaining: number
    @db.compute.host
    badge?: string
    @meta.label 'Card'
    @db.compute.host 'agentId'
    @db.compute.host 'detail'
    card?: { text: string }
    @db.compute.host 'items'
    sum?: number
    @db.compute.host 'detail.note'
    @db.compute.host 'agentName'
    note?: string
}

@db.view 'agent_load'
@db.view.for Ticket
@db.view.joins Agent, `Agent.id = Ticket.agentId`
export interface AgentLoad {
    name: Agent.name
    @db.agg.sum 'estimate'
    estimate: number
    @db.agg.count
    tickets: number
    @db.compute.host 'name'
    initials?: string
}
