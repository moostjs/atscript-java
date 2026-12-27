// `@expect.unknownProps`: what becomes of the unknown fields of one object, whatever the option says
@expect.unknownProps 'strip'
export interface LaxExtra {
    a?: number
}

export interface LaxPlain {
    a?: number
}

@expect.unknownProps 'strip'
export interface LaxMeta {
    a?: number
    in?: LaxPlain
}

@expect.unknownProps 'ignore'
export interface LaxOpen {
    a?: number
    in?: LaxPlain
}

@expect.unknownProps 'error'
export interface LaxClosed {
    a?: number
    in?: LaxPlain
}

export interface LaxFields {
    type?: LaxMeta

    @expect.unknownProps 'strip'
    strip?: LaxPlain

    @expect.unknownProps 'ignore'
    open?: LaxPlain

    @expect.unknownProps 'error'
    closed?: LaxPlain

    @expect.unknownProps 'error'
    other?: LaxMeta

    @expect.unknownProps 'strip'
    inline?: {
        a?: number
        in?: { a?: number }
    }

    plain?: LaxPlain
    list?: LaxMeta[]
    pair?: [LaxMeta, LaxPlain]
    imported?: LaxExtra
    maybe?: LaxMeta | null
}

export interface LaxCounted {
    @expect.minKeys 1
    @expect.maxKeys 1
    @expect.unknownProps 'strip'
    strip?: LaxPlain

    @expect.minKeys 1
    @expect.maxKeys 1
    @expect.unknownProps 'ignore'
    open?: LaxPlain

    @expect.minKeys 1
    @expect.maxKeys 1
    meta?: LaxMeta | null
}

@expect.unknownProps 'strip'
export interface LaxPatterned {
    a?: number
    [/^x/]: number
}

export interface LaxChild extends LaxMeta {
    b?: number
}

export type LaxMixed = LaxMeta & { b?: number }

export type LaxAlias = LaxMeta

export interface LaxLeft {
    a: number
}

export interface LaxRight {
    a: number
    b?: number
    in?: LaxMeta
}

@expect.unknownProps 'strip'
export interface LaxLoose {
    a: number
    c?: number
}

export interface LaxUnions {
    // (the strict ones first, the tolerant one takes the rest)
    last?: LaxLeft | LaxRight | LaxLoose
    first?: LaxLoose | LaxRight
    nested?: { x: LaxRight } | { x: LaxLoose }
    kind?: LaxCatLike | LaxDogLike
}

@expect.unknownProps 'strip'
export interface LaxCatLike {
    kind: 'cat'
    a?: number
}

export interface LaxDogLike {
    kind: 'dog'
    a?: number
}

@expect.unknownProps 'strip'
export interface LaxTree {
    a?: number
    in?: LaxTree
    @expect.unknownProps 'error'
    strict?: LaxTree
}

export interface LaxAgain {
    a?: number
    @expect.unknownProps 'ignore'
    in?: LaxAgain
}

export interface LaxEdited {
    x?: LaxPlain
    y?: LaxMeta
}

annotate LaxEdited {
    @expect.unknownProps 'strip'
    x
    @expect.unknownProps 'error'
    y
}

export annotate LaxPlain as LaxRenamed {
    @meta.label 'Renamed'
}

@expect.unknownProps 'strip'
export annotate LaxPlain as LaxTolerant {
    @meta.label 'a'
    a
}
