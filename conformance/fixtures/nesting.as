// Unions nested in their own branches, without a discriminator: every branch is tried.
export type Expr = number | { left: Expr, op: string } | { left: Expr, fn: string }

export type Chain =
    { d: Chain, k: 'k0', j: 'j0' } | { d: Chain, k: 'k1', j: 'j1' } | { d: Chain, k: 'k2', j: 'j2' }
    | { d: Chain, k: 'k3', j: 'j3' } | 'end'

export type Doc = { kind: 'a', expr: Expr } | { kind: 'b', expr: Expr }
