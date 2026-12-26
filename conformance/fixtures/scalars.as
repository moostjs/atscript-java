export interface Scalars {
    email?: string.email
    phone?: string.phone
    date?: string.date
    day?: string.day
    isoDate?: string.isoDate
    uuid?: string.uuid
    url?: string.url
    ipv4?: string.ipv4
    ipv6?: string.ipv6
    ip?: string.ip
    char?: string.char
    positive?: number.positive
    negative?: number.negative
    int8?: number.int.int8
    uint16?: number.int.uint16
    int64?: number.int.int64
    anything?: unknown
    nothing?: null
    yes?: boolean.true
    literal?: 1 | 2.5 | 'a'
}

export interface Bounds {
    @expect.exclusiveMin 0, 'More than zero'
    @expect.exclusiveMax 5
    open?: number
    @expect.min 0.1
    @expect.max 1e21
    closed?: number
    @expect.message 'Give a number'
    messaged?: number
    @meta.required 'Say something'
    required?: string
    @meta.required
    orNull?: string | null
    @expect.min 2
    orNumber?: number | null
    mixed?: number | string | null
}
