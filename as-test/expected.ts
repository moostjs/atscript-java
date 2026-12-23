/**
 * Tests of `as-test` the Java server does not pass, and why. `run.ts` fails for any other test that
 * fails, and for one named here that passes: then its line has to go.
 *
 * A test is named by its number; `98.0*` names all that start so. What only differs in how a test
 * asks (a method of the TypeScript library, a trace of its inner calls) says nothing about the
 * answers of the server: those tests are `inside`.
 */
export interface Expected {
  /**
   * `missing`: Java cannot do it yet. `differs`: it does so on purpose, and always will. `inside`:
   * the test looks into the TypeScript server, or uses its library.
   */
  kind: 'missing' | 'differs' | 'inside'
  why: string
  /** The database it is about; all where nothing is said. */
  on?: 'postgres' | 'sqlite' | 'mysql' | 'mongodb'
  /** It may pass as well, for reasons that are not of the Java server. */
  either?: true
  tests: string[]
}

export const EXPECTED: Expected[] = [
  // ── Missing ───────────────────────────────────────────────────────────────
  {
    kind: 'missing',
    why: 'changes of many rows by a filter (`updateMany`), and of versions alone (`touchMany`), from code of the application',
    tests: [
      '88.1', '88.2', '88.3', '88.4', '88.5', '88.6', '88.7', '88.8', '88.9', '88.10', '88.11a', '88.12', '88.14',
      '88.15', '88.16', '64.*', '98.21a', '98.21b', '98.21c', '162.10', '162.11',
      '172.*', '174.27', '174.28',
    ],
  },
  { kind: 'missing', why: 'old ids that lead to a row (`resolveRowIds`)', tests: ['109.1', '109.4', '109.5', '109.6', '109.8', '109.9', '109.1*', '109.20', '109.21', '109.22', '109.23', '109.24'] },
  {
    kind: 'missing',
    why: 'the rows of a client\'s query, for an endpoint of the application (`resolveQuery`)',
    tests: ['159.*', '160.8', '181.11', '181.17'],
  },
  {
    kind: 'missing',
    why: 'rules for the controls of a request: refuse some, switch off totals of totals, change a limit',
    tests: ['95.3', '95.5', '103.16', '169.1', '169.13', '169.14'],
  },
  { kind: 'missing', on: 'mongodb', why: 'Atlas Search (`@db.mongo.search.*`)', tests: ['66.8'] },

  // ── On purpose ────────────────────────────────────────────────────────────
  {
    kind: 'differs',
    why: 'one `rules()` says what a request sees, for reads and actions alike',
    tests: ['103.12', '103.13', '103.19'],
  },
  {
    kind: 'differs',
    why: 'a field is visible or not: there is none that is hidden but answered, or that is answered without being asked for',
    tests: ['80.15', '80.18', '180.7'],
  },
  {
    kind: 'differs',
    why: 'a controller serves the forms of all its actions itself, also of those another one runs',
    tests: ['81.1', '81.3', '81.4'],
  },
  { kind: 'differs', why: 'rules may use `$nor`, there is nothing to refuse', tests: ['63.10'] },
  {
    kind: 'differs',
    why: 'an action that skips rows gets those that are left, without a null for each missing one',
    tests: ['96.4'],
  },
  {
    kind: 'differs',
    why: '`disabled` is the source of a JavaScript function in TypeScript; clients get the answer for each row from both',
    tests: ['84.7'],
  },
  {
    kind: 'differs',
    why: 'an action answers 200 where the TypeScript server answers 201',
    tests: ['103.15'],
  },
  {
    kind: 'differs',
    why: 'rules see a row as the client sent it, or as it is stored: not with its defaults in between',
    tests: ['54.5'],
  },

  // ── Inside the TypeScript server ──────────────────────────────────────────
  { kind: 'inside', why: 'JSON has no `undefined`, nor has Java', tests: ['55.1', '55.2', '55.3', '55.5', '55.6'] },
  {
    kind: 'inside',
    why: 'the order of the calls for a delegated action: Java leaves refused rows out of a batch before its handler, and does not send it twice',
    tests: ['102.13', '104.1'],
  },
  {
    kind: 'inside',
    why: 'methods of its library with no request behind them',
    tests: [
      '96.7', '53.9', '86.12', '91.3', '91.6', '91.10', '91.11', '92.1', '92.2', '92.3', '92.8', '92.9', '98.16',
      '98.18d', '108.20', '108.20b', '108.22', '162.15',
      '167.14',
    ],
  },
  {
    kind: 'inside',
    why: 'a second server, the TypeScript one, with its controllers in another order: it starts or not as its packages are linked',
    either: true,
    tests: ['161R.*'],
  },
  {
    kind: 'inside',
    why: 'the filter a search becomes, before it is SQL',
    tests: ['181.1', '181.2', '181.3', '181.4', '181.5', '181.6', '181.8', '181.9'],
  },
  {
    kind: 'inside',
    on: 'mongodb',
    why: 'which of its methods it calls, on a table only MongoDB has',
    tests: ['97.17', '101.10'],
  },
  {
    kind: 'inside',
    why: 'which of its methods it calls, how often and with what',
    tests: [
      '95.12', '97.5', '97.6', '97.7', '97.9', '97.11', '97.14', '98.0e', '98.19', '98.25', '101.2', '101.3',
      '101.4', '101.5', '101.6', '101.7', '103.2', '103.8', '103.9', '103.10',
    ],
  },
]
