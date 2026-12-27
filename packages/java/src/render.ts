/**
 * Java classes for a type graph: a record per object type, an enum per union of string literals, an
 * interface per union of objects. Everything else is a plain Java type.
 */
import type { TGraph, TGraphDef, TGraphNode } from './graph.ts'
import type { TJsonSchemas } from './schemas.ts'
import { constantName, memberName, packageSegment, quote, typeName, unique } from './names.ts'

export interface TJavaOptions {
  /** The package of the models at the root directory; subdirectories are subpackages. */
  package: string
  /** The JSON Schemas of the types, for `jsonSchema()` in Java. */
  schemas?: TJsonSchemas
  /** The same for what AI assistants give to tools. */
  toolSchemas?: TJsonSchemas
}

export interface TJavaFile {
  path: string
  content: string
  /** Not a Java source: belongs with the resources. */
  resource?: true
}

export const MODELS_CLASS = 'AtscriptModels'
export const MODELS_RESOURCE = 'atscript-models.json'
export const SCHEMAS_RESOURCE = 'atscript-schemas.json'
export const TOOL_SCHEMAS_RESOURCE = 'atscript-tool-schemas.json'
export const GENERATED_HEADER = '// Generated from Atscript models. Changes are lost.'

/** A class to generate. */
interface TClass {
  shape: 'record' | 'enum' | 'interface'
  pkg: string
  /** The name to use in its package (`Order.Payment`). */
  name: string
  def: TGraphDef
  node: number
  /** How the graph names it, for an exported type. */
  source?: { file: string; name: string }
  outer?: TClass
  inner: TClass[]
  /** Names of nested classes taken. */
  taken: Set<string>
  /** The unions it is a branch of. */
  unions: TClass[]
}

/** A Java type, and how values of it are read and written. */
interface TJava {
  /** Boxed; the only form generics and nullable values can use. */
  type: string
  primitive?: string
  /** Java expressions for a JSON value `v` and back. */
  read: (v: string) => string
  write: (v: string) => string
}

/** The names generated code uses from elsewhere, written `#Name` until a file's imports are known. */
const LIBRARY: Record<string, string> = {
  AtEnum: 'dev.atscript.AtEnum',
  AtModel: 'dev.atscript.AtModel',
  AtType: 'dev.atscript.AtType',
  Bind: 'dev.atscript.Bind',
  BigDecimal: 'java.math.BigDecimal',
  Boolean: 'java.lang.Boolean',
  Double: 'java.lang.Double',
  IllegalArgumentException: 'java.lang.IllegalArgumentException',
  Integer: 'java.lang.Integer',
  LinkedHashMap: 'java.util.LinkedHashMap',
  List: 'java.util.List',
  Long: 'java.lang.Long',
  Map: 'java.util.Map',
  Nullable: 'org.jspecify.annotations.Nullable',
  Object: 'java.lang.Object',
  Override: 'java.lang.Override',
  String: 'java.lang.String',
}

const plain = (type: string, method: string, primitive?: string): TJava => ({
  type,
  primitive,
  read: v => `#Bind.${method}(${v})`,
  write: v => v,
})

const STRING = plain('#String', 'string')
const OBJECT: TJava = { type: '#Object', read: v => v, write: v => v }
/** How deep classes nest before one gets a file of its own. */
const MAX_NESTING = 6

const INT32_TAGS = ['int8', 'int16', 'int32', 'uint8', 'uint16']

export function renderJava(graph: TGraph, options: TJavaOptions): TJavaFile[] {
  return new Renderer(graph, options).render()
}

class Renderer {
  private readonly graph: TGraph
  private readonly root: string
  private readonly schemas?: TJsonSchemas
  private readonly toolSchemas?: TJsonSchemas
  private readonly classes: TClass[] = []
  private readonly byNode = new Map<number, TClass>()
  private readonly byDef = new Map<number, TClass>()
  /** The classes with a file of their own, by full name in lower case (file systems may ignore case). */
  private readonly top = new Map<string, TClass>()
  /** The classes a class needs to know its supertypes, by top-level class. */
  private readonly needs = new Map<TClass, Set<TClass>>()
  /** The types being looked into: one met again inside itself has no Java type but Object. */
  private readonly open = new Set<number>()
  /** The defs with one `cut` have one structure: one class serves them. */
  private readonly canonical: number[]
  /** The object defs that keep unknown properties somewhere (`@expect.unknownProps 'ignore'`). */
  private readonly keeping = new Set<number>()

  constructor(graph: TGraph, options: TJavaOptions) {
    this.graph = graph
    this.root = options.package
    this.schemas = options.schemas
    this.toolSchemas = options.toolSchemas
    const firsts = new Map<number, number>()
    this.canonical = graph.defs.map((def, i) => {
      if (def.cut === undefined) {
        return i
      }
      const first = firsts.get(def.cut) ?? i
      firsts.set(def.cut, first)
      return first
    })
    graph.nodes.forEach((node, i) => {
      if (node.m?.['expect.unknownProps'] === 'ignore') {
        this.keeping.add(this.defIndex(i))
      }
    })
  }

  private defIndex(node: number): number {
    return this.canonical[this.graph.nodes[node].t]
  }

  private def(node: number): TGraphDef {
    return this.graph.defs[this.graph.nodes[node].t]
  }

  /** `look` at the def of `node`, or `again` when that is what is being done already. */
  private within<T>(node: number, again: T, look: () => T): T {
    const def = this.defIndex(node)
    if (this.open.has(def)) {
      return again
    }
    this.open.add(def)
    try {
      return look()
    } finally {
      this.open.delete(def)
    }
  }

  render(): TJavaFile[] {
    this.nameClasses()
    const files: TJavaFile[] = this.classes
      .filter(c => !c.outer)
      .map(c => ({ path: `${c.pkg.replaceAll('.', '/')}/${c.name}.java`, content: this.file(c) }))
    const dir = this.root.replaceAll('.', '/')
    files.push(
      { path: `${dir}/${MODELS_CLASS}.java`, content: this.modelsClass() },
      { path: `${dir}/${MODELS_RESOURCE}`, content: `${JSON.stringify(this.graph)}\n`, resource: true }
    )
    for (const [resource, schemas] of [[SCHEMAS_RESOURCE, this.schemas], [TOOL_SCHEMAS_RESOURCE, this.toolSchemas]] as const) {
      if (schemas) files.push({ path: `${dir}/${resource}`, content: `${JSON.stringify(schemas)}\n`, resource: true })
    }
    return files
  }

  private modelsClass(): string {
    return [
      GENERATED_HEADER,
      `package ${this.root};`,
      '',
      'import dev.atscript.AtGraph;',
      '',
      '/** The Atscript models of this package and the ones below it. */',
      `public final class ${MODELS_CLASS} {`,
      `  public static final AtGraph GRAPH = AtGraph.load(${MODELS_CLASS}.class, ${quote(MODELS_RESOURCE)}, ${quote(SCHEMAS_RESOURCE)}, ${quote(TOOL_SCHEMAS_RESOURCE)});`,
      '',
      `  private ${MODELS_CLASS}() {}`,
      '}',
      '',
    ].join('\n')
  }

  // Which classes there are

  private nameClasses(): void {
    const top = this.top
    const exported: TClass[] = []
    for (const [file, types] of Object.entries(this.graph.files)) {
      const dirs = file.split('/').slice(0, -1)
      if (dirs.includes('..')) {
        throw new Error(`${file} lies outside the models directory: it has no Java package`)
      }
      const pkg = [this.root, ...dirs.map(dir => packageSegment(dir.replace(/^@/, '')))].join('.')
      for (const [name, node] of Object.entries(types)) {
        const shape = this.shape(node)
        if (!shape || this.isAlias(node)) {
          continue
        }
        const c = this.newClass(shape, pkg, typeName(name), node)
        c.source = { file, name }
        const key = `${pkg}.${c.name}`.toLowerCase()
        const other = top.get(key)
        if (other || c.name === MODELS_CLASS) {
          throw new Error(
            `${file}: Java class ${pkg}.${c.name} is ` +
              (other ? `also ${other.source!.name} of ${other.source!.file}` : 'reserved') +
              ': rename the type or move the file to another directory'
          )
        }
        top.set(key, c)
        this.byNode.set(node, c)
        exported.push(c)
      }
    }
    for (const c of exported) {
      if (!this.byDef.has(this.defIndex(c.node))) {
        this.byDef.set(this.defIndex(c.node), c)
      }
    }
    // (types with fewer properties first: a nested type inherited by others is its parent's)
    const size = (c: TClass) => c.def.props?.length ?? 0
    for (const c of [...exported].sort((a, b) => size(a) - size(b))) {
      this.nameNested(c, false)
    }
    for (const c of [...this.classes]) {
      this.nameNested(c, true)
    }
    for (const c of this.classes) {
      if (c.shape === 'interface') {
        for (const branch of this.branches(c)) {
          branch.unions.push(c)
        }
      }
    }
  }

  private newClass(shape: TClass['shape'], pkg: string, name: string, node: number): TClass {
    const taken = new Set<string>()
    const c: TClass = { shape, pkg, name, def: this.def(node), node, inner: [], taken, unions: [] }
    this.classes.push(c)
    return c
  }

  /** Names the classes nested in `c`; `refs`: also those another type's field should have named. */
  private nameNested(c: TClass, refs: boolean): void {
    if (c.shape === 'record') {
      for (const [name, prop] of c.def.props!) {
        this.nameBelow(c, prop, typeName(name), refs)
      }
      for (const pattern of c.def.patterns ?? []) {
        this.nameBelow(c, pattern.n, 'Entry', refs)
      }
    } else if (c.shape === 'interface') {
      this.nonNull(c.node).forEach((item, i) => this.nameBelow(c, item, `Option${i + 1}`, refs))
    }
  }

  private nameBelow(outer: TClass, node: number, name: string, refs: boolean): void {
    const { ref } = this.graph.nodes[node]
    if (ref && !refs) {
      return
    }
    if (this.classOf(node)) {
      return
    }
    const def = this.def(node)
    const shape = this.shape(node)
    const path = outer.name.split('.')
    // (class files are named after every class around them: file systems limit that)
    const deep = path.length >= MAX_NESTING
    if (shape && (deep || (shape === 'interface' && this.wouldCycle(outer, node)))) {
      const base = `${deep ? path[0] : path.join('')}${name}`
      let simple = base
      for (let n = 2; this.top.has(`${outer.pkg}.${simple}`.toLowerCase()); n++) {
        simple = `${base}${n}`
      }
      const c = this.newClass(shape, outer.pkg, simple, node)
      this.top.set(`${outer.pkg}.${simple}`.toLowerCase(), c)
      this.byDef.set(this.defIndex(node), c)
      this.nameNested(c, refs)
      return
    }
    if (shape) {
      const names = new Set([...outer.taken])
      for (let c: TClass | undefined = outer; c; c = c.outer) {
        names.add(c.name.split('.').at(-1)!)
      }
      // (a nested class would hide the library's of that name)
      const simple = unique(name in LIBRARY ? `${name}Value` : name, names)
      outer.taken.add(simple)
      const c = this.newClass(shape, outer.pkg, `${outer.name}.${simple}`, node)
      c.outer = outer
      outer.inner.push(c)
      this.byDef.set(this.defIndex(node), c)
      this.nameNested(c, refs)
      return
    }
    const items = def.k === 'array' ? [def.of!] : (def.patterns ?? []).map(p => p.n)
    if (def.k === 'union') {
      items.push(...this.nonNull(node))
    }
    if (items.length === 1) {
      const single = name.replace(/(?<=[^s])s$/, '')
      this.within(node, undefined, () => this.nameBelow(outer, items[0], single, refs))
    }
  }

  /**
   * Whether an interface nested in `outer` could not be implemented by its branches: a class cannot
   * have a supertype nested in itself, or in a class that has one nested in it (`Category { parent:
   * Category | Root }`). Remembers the need when it can.
   */
  private wouldCycle(outer: TClass, node: number): boolean {
    const topOf = (c: TClass): TClass => (c.outer ? topOf(c.outer) : c)
    const home = topOf(outer)
    const branches = this.nonNull(node).flatMap(i => this.classOf(i) ?? []).map(topOf)
    const reached = new Set<TClass>([home])
    for (const c of reached) {
      this.needs.get(c)?.forEach(other => reached.add(other))
    }
    if (branches.some(branch => reached.has(branch))) {
      return true
    }
    for (const branch of branches) {
      this.needs.set(branch, (this.needs.get(branch) ?? new Set()).add(home))
    }
    return false
  }

  /** The class a type is generated as; undefined for one that is a plain Java type. */
  private shape(node: number): TClass['shape'] | undefined {
    const def = this.def(node)
    if (def.k === 'object') {
      return def.props!.length > 0 ? 'record' : undefined
    }
    if (def.k === 'union') {
      const items = this.nonNull(node)
      if (items.length > 1 && items.every(i => typeof this.def(i).v === 'string')) {
        return 'enum'
      }
      if (items.length > 1 && items.every(i => this.def(i).k === 'object' && this.shape(i))) {
        return 'interface'
      }
    }
    return undefined
  }

  /** Whether an exported type is another named type under a second name. */
  private isAlias(node: number): boolean {
    const { ref, t } = this.graph.nodes[node]
    return ref !== undefined && ref[1] === '' && this.graph.nodes[ref[0]].t === t
  }

  private nonNull(node: number): number[] {
    return this.def(node).items!.filter(i => this.def(i).d !== 'null')
  }

  private hasNull(node: number): boolean {
    const def = this.def(node)
    return (
      def.d === 'null' ||
      (def.k === 'union' && this.within(node, false, () => def.items!.some(i => this.hasNull(i))))
    )
  }

  private classOf(node: number): TClass | undefined {
    const { ref } = this.graph.nodes[node]
    return (
      this.byNode.get(node) ??
      (ref && ref[1] === '' ? this.classOf(ref[0]) : undefined) ??
      this.byDef.get(this.defIndex(node))
    )
  }

  private branches(union: TClass): TClass[] {
    return [...new Set(this.nonNull(union.node).map(i => this.classOf(i)!))]
  }

  // Java types

  private java(node: number, from: TClass): TJava {
    const def = this.def(node)
    const c = this.classOf(node)
    if (c) {
      const type = this.nameIn(c, from)
      return c.shape === 'enum'
        ? { type, read: v => `#Bind.value(${v}, ${type}::from)`, write: v => `${type}.json(${v})` }
        : { type, read: v => `#Bind.value(${v}, ${type}::from)`, write: v => `#Bind.json(${v})` }
    }
    if (def.k === '') {
      return this.scalar(this.graph.nodes[node], def)
    }
    return this.within(node, OBJECT, () => this.composite(node, def, from))
  }

  private composite(node: number, def: TGraphDef, from: TClass): TJava {
    if (def.k === 'array') {
      const of = this.java(def.of!, from)
      return {
        type: `#List<${of.type}>`,
        read: v => `#Bind.list(${v}, ${lambda(of.read)})`,
        write: v => (of.write('x') === 'x' ? v : `#Bind.listJson(${v}, ${lambda(of.write)})`),
      }
    }
    if (def.k === 'object') {
      const of = this.patternType(def, from)
      return {
        type: `#Map<#String, ${of.type}>`,
        read: v => `#Bind.map(${v}, ${lambda(of.read)})`,
        write: v => (of.write('x') === 'x' ? v : `#Bind.mapJson(${v}, ${lambda(of.write)})`),
      }
    }
    if (def.k === 'union') {
      // (one type besides null, or literals of one kind)
      const types = this.nonNull(node).map(i => this.java(i, from))
      if (types.length > 0 && types.every(t => t.type === types[0].type)) {
        return types.length === 1 || !types[0].type.includes('<') ? types[0] : OBJECT
      }
    }
    return OBJECT
  }

  private patternType(def: TGraphDef, from: TClass): TJava {
    const types = (def.patterns ?? []).map(p => this.java(p.n, from))
    return types.length > 0 && types.every(t => t.type === types[0].type) ? types[0] : OBJECT
  }

  private scalar(node: TGraphNode, def: TGraphDef): TJava {
    switch (def.d) {
      case 'string':
        return STRING
      case 'boolean':
        return plain('#Boolean', 'bool', 'boolean')
      case 'number': {
        if (def.tags?.some(t => INT32_TAGS.includes(t))) {
          return plain('#Integer', 'int32', 'int')
        }
        const whole = def.v === undefined ? node.m?.['expect.int'] : Number.isSafeInteger(def.v)
        return whole ? plain('#Long', 'integer', 'long') : plain('#Double', 'number', 'double')
      }
      case 'decimal':
        return { ...plain('#BigDecimal', 'decimal'), write: v => `#Bind.text(${v})` }
      case 'long':
        return { ...plain('#Long', 'int64', 'long'), write: v => `#Bind.text(${v})` }
      default:
        return OBJECT
    }
  }

  private nameIn(c: TClass, from: TClass): string {
    return c.pkg === from.pkg ? c.name : `${c.pkg}.${c.name}`
  }

  // Sources

  private file(c: TClass): string {
    // (a model may be called List, or String: the library's then goes by its full name)
    const clash = new Set(
      this.classes.filter(o => o.pkg === c.pkg).map(o => o.name.split('.').at(-1)!)
    )
    const imports = new Set<string>()
    const resolve = (name: string) => {
      const full = LIBRARY[name]
      if (clash.has(name)) {
        return full
      }
      if (!full.startsWith('java.lang.')) {
        imports.add(`import ${full};`)
      }
      return name
    }
    const body = replaceCode(this.body(c, ''), /@#Nullable #(\w+)|#(\w+)/g, (_, type, name) =>
      // (the annotation stands before the simple name: `java.util.@Nullable List`)
      type ? resolve(type).replace(/\w+$/, `@${resolve('Nullable')} $&`) : resolve(name)
    )
    return [
      GENERATED_HEADER,
      `package ${c.pkg};`,
      '',
      ...(imports.size > 0 ? [...[...imports].sort(), ''] : []),
      body,
    ].join('\n')
  }

  private body(c: TClass, indent: string): string {
    const lines =
      c.shape === 'record' ? this.record(c) : c.shape === 'enum' ? this.enum(c) : this.union(c)
    const doc = this.graph.nodes[c.node].m?.['meta.description']
    const out = [...(typeof doc === 'string' ? javadoc(doc) : []), ...lines]
    for (const inner of c.inner) {
      out.push('', ...this.body(inner, '  ').trimEnd().split('\n'))
    }
    out.push('}')
    return `${out.map(line => (line ? indent + line : line)).join('\n')}\n`
  }

  private simple(c: TClass): string {
    return c.name.split('.').at(-1)!
  }

  /** `public static final AtType<…> TYPE = …` of an exported type. */
  private typeConstant(c: TClass, modifiers = 'public static final '): string[] {
    const name = this.simple(c)
    const models = c.pkg === this.root ? MODELS_CLASS : `${this.root}.${MODELS_CLASS}`
    const node = c.source
      ? `${models}.GRAPH.type(${quote(c.source.file)}, ${quote(c.source.name)})`
      : `${models}.GRAPH.node(${c.node})`
    return [`  ${modifiers}#AtType<${name}> TYPE =`, `      new #AtType<>(${name}.class, ${node}, ${name}::from);`]
  }

  private record(c: TClass): string[] {
    const name = this.simple(c)
    const props = c.def.props!.filter(([, node]) => this.def(node).d !== 'phantom')
    // (`my_key` keeps its name, whatever `my-key` before it becomes)
    const taken = new Set(props.map(([prop]) => prop).filter(prop => memberName(prop) === prop))
    const constants: string[] = []
    const components: string[] = []
    const reads: string[] = []
    const writes: string[] = []
    for (const [prop, node] of props) {
      const def = this.def(node)
      const { opt, m } = this.graph.nodes[node]
      const member = taken.has(prop) ? prop : unique(memberName(prop), taken)
      const java = this.java(node, c)
      if (def.v !== undefined && !opt) {
        // (a value there is no choice about: `kind: 'card'`)
        const value = literal(def.v, java)
        constants.push('', `  /** Always {@code ${javadocText(value)}}. */`)
        constants.push(`  public ${java.primitive ?? java.type} ${member}() {`, `    return ${value};`, '  }')
        writes.push(`    out.put(${quote(prop)}, ${member}());`)
        continue
      }
      const nullable = opt !== undefined || this.hasNull(node)
      const type = nullable ? nullableType(java.type) : (java.primitive ?? java.type)
      const doc = m?.['meta.description'] ?? m?.['meta.label']
      const comment = typeof doc === 'string' ? `    /* ${doc.replace(/\*\/|\s+/g, ' ').trim()} */\n` : ''
      components.push(`${comment}    ${type} ${member}`)
      reads.push(java.read(`json.get(${quote(prop)})`))
      const put = `out.put(${quote(prop)}, ${java.write(member)});`
      writes.push(...(opt ? [`    if (${member} != null) {`, `      ${put}`, '    }'] : [`    ${put}`]))
    }
    const keeps = this.keeping.has(this.defIndex(c.node))
    if (c.def.patterns || keeps) {
      const of = keeps ? OBJECT : this.patternType(c.def, c)
      const member = unique('others', taken)
      const declared = props.map(([prop]) => `, ${quote(prop)}`).join('')
      const what = keeps ? 'Properties the type does not have.' : 'Properties matched by name pattern.'
      components.push(`    /* ${what} */\n    #Map<#String, ${of.type}> ${member}`)
      reads.push(`#Bind.rest(json, ${lambda(of.read)}${declared})`)
      writes.push(`    out.putAll(${of.write('x') === 'x' ? member : `#Bind.mapJson(${member}, ${lambda(of.write)})`});`)
    }
    if (components.length > 120) {
      throw new Error(`${c.name}: a Java record cannot have ${components.length} properties`)
    }
    const interfaces = c.unions.length > 0 ? c.unions.map(u => this.nameIn(u, c)) : ['#AtModel']
    const head = components.length > 0 ? `(\n${components.join(',\n')})` : '()'
    return [
      ...`public record ${name}${head} implements ${interfaces.join(', ')} {`.split('\n'),
      ...this.typeConstant(c),
      ...constants,
      '',
      '  /** Reads a valid JSON value; {@code TYPE.parse} validates first. */',
      `  public static ${name} from(#Object value) {`,
      ...(reads.length > 0 ? ['    #Map<#String, #Object> json = #Bind.object(value);'] : []),
      `    return new ${name}(${reads.length > 0 ? `\n        ${reads.join(',\n        ')}` : ''});`,
      '  }',
      '',
      '  @#Override',
      '  public #Map<#String, #Object> toMap() {',
      '    #Map<#String, #Object> out = new #LinkedHashMap<>();',
      ...writes,
      '    return out;',
      '  }',
    ]
  }

  private enum(c: TClass): string[] {
    const name = this.simple(c)
    const taken = new Set<string>(['TYPE'])
    const values = this.nonNull(c.node).map(i => this.def(i).v as string)
    const constants = values.map(v => `  ${unique(constantName(v), taken)}(${quote(v)})`)
    return [
      `public enum ${name} implements #AtEnum {`,
      `${constants.join(',\n')};`,
      '',
      ...(c.source ? [...this.typeConstant(c), ''] : []),
      '  private final #String value;',
      '',
      `  ${name}(#String value) {`,
      '    this.value = value;',
      '  }',
      '',
      '  /** The value in JSON. */',
      '  @#Override',
      '  public #String value() {',
      '    return value;',
      '  }',
      '',
      '  /** The constant of a JSON value. */',
      `  public static ${name} from(#Object value) {`,
      `    for (${name} item : values()) {`,
      '      if (item.value.equals(value)) {',
      '        return item;',
      '      }',
      '    }',
      `    throw new #IllegalArgumentException("Not a ${name}: " + value);`,
      '  }',
      '',
      `  public static #Object json(${name} item) {`,
      '    return item == null ? null : item.value;',
      '  }',
    ].flatMap(line => line.split('\n'))
  }

  private union(c: TClass): string[] {
    const name = this.simple(c)
    const branches = this.branches(c)
    const items = this.nonNull(c.node)
    const types = [...new Set(items.map(i => `${this.nameIn(this.classOf(i)!, c)}.TYPE`))]
    // (sealed interfaces and their classes must share a package)
    const sealed = branches.every(b => b.pkg === c.pkg)
    const permits = branches.map(b => this.nameIn(b, c)).join(', ')
    return [
      sealed
        ? `public sealed interface ${name} extends #AtModel permits ${permits} {`
        : `public interface ${name} extends #AtModel {`,
      ...this.typeConstant(c, ''),
      '',
      '  /** Reads a valid JSON value as the first type it matches. */',
      `  static ${name} from(#Object value) {`,
      `    return #Bind.union(value, ${types.join(', ')});`,
      '  }',
    ]
  }
}

/** A method reference where the expression is one call of its argument, else a lambda. */
function lambda(expression: (v: string) => string): string {
  // (a lambda in a lambda needs a name of its own)
  let v = 'x'
  for (let n = 2; expression(v).includes(`${v} ->`); n++) {
    v = `x${n}`
  }
  const call = expression(v)
  const direct = new RegExp(`^([#\\w.]+)\\.(\\w+)\\(${v}\\)$`).exec(call)
  const value = new RegExp(`^#Bind\\.value\\(${v}, ([\\w.]+::\\w+)\\)$`).exec(call)
  return value ? value[1] : direct ? `${direct[1]}::${direct[2]}` : `${v} -> ${call}`
}

function nullableType(type: string): string {
  // (the annotation stands before the simple name: `a.b.@Nullable C`)
  const end = type.search(/<|$/)
  const at = type.lastIndexOf('.', end) + 1
  return `${type.slice(0, at)}@#Nullable ${type.slice(at)}`
}

function literal(value: string | number | boolean, java: TJava): string {
  if (typeof value === 'string') {
    return quote(value)
  }
  return java.type === '#Long' ? `${value}L` : java.type === '#Double' ? `${value}d` : String(value)
}

function javadocText(text: string): string {
  return text.replaceAll('*/', '*&#47;').replaceAll('}', '&#125;').replaceAll('\\u', '\\ u')
}

function javadoc(text: string): string[] {
  const safe = text
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('*/', '*&#47;')
    .replaceAll('@', '&#64;')
    .replaceAll('\\u', '&#92;u')
  const lines = safe.split('\n')
  return lines.length === 1 ? [`/** ${safe} */`] : ['/**', ...lines.map(l => ` * ${l}`), ' */']
}

/** `replace` outside string literals and comments. */
function replaceCode(
  text: string,
  pattern: RegExp,
  by: (match: string, ...names: string[]) => string
): string {
  return text.replace(/"(?:[^"\\]|\\.)*"|\/\*[\s\S]*?\*\/|[^"/]+|\//g, part =>
    /^("|\/\*)/.test(part) ? part : part.replace(pattern, by)
  )
}
