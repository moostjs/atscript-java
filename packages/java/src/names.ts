/** Java names for Atscript names. */

const KEYWORDS = new Set(
  ('abstract assert boolean break byte case catch char class const continue default do double else enum ' +
    'extends final finally float for goto if implements import instanceof int interface long native new ' +
    'package private protected public return short static strictfp super switch synchronized this throw ' +
    'throws transient try void volatile while true false null _').split(' ')
)

/** Names a record component cannot have, and those of the members every generated class has. */
const RESERVED = new Set(
  'clone finalize getClass hashCode notify notifyAll toString wait equals toMap TYPE'.split(' ')
)

/** `name` with everything Java does not allow in a name replaced by `_`. */
function identifier(name: string): string {
  const clean = name.replace(/[^\p{L}\p{Nl}\p{Nd}_]/gu, '_')
  return clean === '' || /^\p{Nd}/u.test(clean) ? `_${clean}` : clean
}

export function memberName(name: string): string {
  const id = identifier(name)
  return KEYWORDS.has(id) || RESERVED.has(id) ? `${id}_` : id
}

export function typeName(name: string): string {
  const id = identifier(name)
    .replace(/^_+(?=\p{L})/u, '')
    .replace(/_+(\p{L})/gu, (_, c: string) => c.toUpperCase())
  const pascal = id[0].toUpperCase() + id.slice(1)
  return KEYWORDS.has(pascal) ? `${pascal}_` : pascal
}

export function constantName(value: string): string {
  const id = identifier(value.replace(/([\p{Ll}\p{Nd}])(\p{Lu})/gu, '$1_$2')).toUpperCase()
  return /[^_]/.test(id) ? id : `VALUE${id}`
}

export function packageSegment(name: string): string {
  const id = identifier(name).toLowerCase()
  return KEYWORDS.has(id) ? `${id}_` : id
}

/** `base`, numbered when `taken` has it; the result is added. */
export function unique(base: string, taken: Set<string>): string {
  let name = base
  for (let n = 2; taken.has(name); n++) {
    name = `${base}${n}`
  }
  taken.add(name)
  return name
}

/** A Java string literal. */
export function quote(text: string): string {
  return JSON.stringify(text).replace(/\\u([0-9a-f]{4})/g, (_, hex: string) =>
    // (Java reads \\u escapes before it reads literals: a control character is written in octal)
    parseInt(hex, 16) < 256 ? `\\${parseInt(hex, 16).toString(8).padStart(3, '0')}` : `\\u${hex}`
  )
}
