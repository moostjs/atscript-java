@normalize.trim
export type Trimmed = string
@normalize.lowercase
export type Lower = string
@normalize.uppercase
export type Upper = string
@normalize.trim
@normalize.lowercase
export type Handle = string
@normalize.trim
@normalize.uppercase
@expect.maxLength 3
export type Code = string
// (lower case first, then upper: the last one wins)
@normalize.uppercase
@normalize.lowercase
@normalize.trim
export type Every = string
export type Slug = string.trimmed

export interface Plain {
    name: string
    at?: { city: string }
}

export annotate Plain as TidyPlain {
    @normalize.trim
    name
    @normalize.uppercase
    at.city
}

export interface Contact {
    handle: Handle
    @normalize.trim
    name: string
    @normalize.lowercase
    nick?: Trimmed
    @normalize.trim
    note?: string | null
    @normalize.lowercase
    status: 'active' | 'blocked' | null
    @normalize.trim
    @normalize.uppercase
    fixed?: 'YES'
    count?: number
    price?: decimal
    big?: long
    any?: unknown
    raw?: string
    handles: Handle[]
    grid?: Upper[][]
    pair?: [Lower, string, Trimmed]
    address?: {
        @normalize.trim
        city: string
        zip: string
        geo?: {
            @normalize.uppercase
            code: string
        }
    }
    labels?: { [*]: Handle }
    owner?: Contact.handle
    ownerCity?: Contact.address.city
    self?: Contact
}

export interface Bag {
    @normalize.trim
    id: string
    [/^x-/]: Upper
    [/^on[A-Z_]/i]: Lower | null
    [/-raw$/]: string
}

// Unions with a discriminator
export interface Cat {
    kind: 'cat'
    @normalize.trim
    name: string
    friend?: Pet
}
export interface Dog {
    kind: 'dog'
    @normalize.uppercase
    name: string
    friend?: Pet
}
export interface Fish { kind: 'fish', name: string }
export type Pet = Cat | Dog | Fish

// Unions of text
export type HandleOrCode = Handle | Code
export type HandleOrNone = 'none' | Handle
export type LowerOrText = Lower | string
@expect.pattern '^[0-9]+$'
export type Digits = string
@normalize.trim
export type Mixed = 'On' | 'off' | Digits | null
@normalize.trim
export type NestedText = (Lower | (Upper | 'no')) | null

// Unions of objects without one
export interface Left {
    @normalize.trim
    a: string
    inner?: { x?: string }
}
export interface Right {
    @normalize.trim
    a: string
    b?: number
}
export interface Short {
    @normalize.uppercase
    @expect.maxLength 2
    a: string
}
export interface Low {
    @normalize.lowercase
    a: string
    name: string
    info?: { a?: string }
}
export type Agreeing = Left | Right
export type Disagreeing = Left | Short
export type Judged = Low | Short
export interface NullableTag {
    tag: 'a' | null
    @normalize.lowercase
    name: string
}
export interface OtherTag {
    tag: 'b'
    @normalize.uppercase
    @expect.maxLength 1
    name: string
}
export type Tagged = NullableTag | OtherTag
export interface OptionalTag {
    tag?: 'c' | 'd'
    @normalize.trim
    name: string
}

export interface Choices {
    code?: HandleOrCode
    contact?: Handle | Digits
    @normalize.uppercase
    mixed?: Mixed
    judged?: Judged
    list?: Judged[]
    agreeing?: Agreeing | Handle
    disagreeing?: Disagreeing | null
    tagged?: Tagged | OptionalTag
    pets?: Pet[] | Pet
    many?: Handle[] | Upper[]
    pairs?: [Handle, Upper] | [Handle] | Handle
    scalar?: Handle | number | {
        @normalize.trim
        v: string
    }
}

// Intersections
export type LeftAndRight = Left & Right
export type Back = Upper & Lower
export interface Parts {
    both?: (Left | Short) & Right
    text?: Upper & Lower
    lower?: Trimmed & Lower
    none?: Trimmed & number
}

// Recursive types
export interface NodeA {
    @normalize.trim
    a: string
    children: Forest[]
}
export interface NodeB {
    @normalize.trim
    b: string
    children: Forest[]
}
export type Forest = NodeA | NodeB
export type TrimmedJson = Trimmed | number | boolean | null | TrimmedJson[] | { [*]: TrimmedJson }
export interface PlainNode { name: string, next?: PlainNode | null, up?: PlainNode[] }
export interface First { second?: Second, name: string }
export interface Second {
    first?: First
    @normalize.lowercase
    name: string
}

// (which branch takes the value is judged without removing anything from it)
@expect.unknownProps 'strip'
export interface LaxCode {
    @normalize.lowercase
    code: string
}
export interface ShortCode {
    @normalize.uppercase
    @expect.maxLength 2
    code: string
}
export interface LaxCodes {
    value: LaxCode | ShortCode
    list?: (LaxCode | ShortCode)[]
}
