<script setup lang="ts">
import { ref } from 'vue'
import MockField from './MockField.vue'
import SectionHead from './SectionHead.vue'
import ProductModel from './snippets/product.md'

/** What each part of the model becomes: in the record, in PostgreSQL and in a request. */
const PARTS = [
  { name: 'Product', record: 'public record Product(', table: 'CREATE TABLE products (', request: 'GET /api/products/query' },
  { name: 'id', record: '  long id,', table: '  id     bigint GENERATED …,', request: 'GET /api/products/one/7' },
  { name: 'name', record: '  String name,', table: '  name   text NOT NULL,', request: '    ?name~=/darjeeling/i' },
  { name: 'code', record: '  String code,', table: '  code   text NOT NULL,', request: '    ?code=BL-007' },
  { name: 'price', record: '  BigDecimal price,', table: '  price  numeric(10,2) NOT NULL,', request: '    ?price>=10&$sort=-price' },
  { name: 'stock', record: '  long stock)', table: '  stock  integer NOT NULL )', request: '    ?stock<50' },
] as const

/** What the endpoint answers. */
const ANSWER = [
  ['id', '[{ "id": 7,'],
  ['name', '   "name": "Darjeeling First Flush",'],
  ['code', '   "code": "BL-007",'],
  ['price', '   "price": "13.40",'],
  ['stock', '   "stock": 48 }]'],
] as const

/** It describes the radio button of the part. */
const MAKES = {
  Product: 'A record, a table and an endpoint',
  id: 'Numbered by the database, hidden in the form',
  name: 'At least two letters, in browser and server',
  code: 'One pattern, checked in browser and server',
  price: 'Exact in Java, in SQL and on screen',
  stock: 'Never below zero',
}

const stage = ref<HTMLElement>()

/** From both sides: a part of the model, or a line of what it becomes. */
function pick(event: Event): void {
  const element = event.target as Element
  const name =
    element.closest('.part')?.querySelector('input')?.value ?? element.closest<HTMLElement>('[data-part]')?.dataset.part
  const input = stage.value?.querySelector<HTMLInputElement>(`input[name=model][value="${name}"]`)
  if (input) input.checked = true
}

/** Where the mouse was: the page moving under it, by a scroll, is no choice. */
let mouse: string | undefined

function move(event: PointerEvent): void {
  if (event.pointerType !== 'mouse') return
  const now = `${event.screenX} ${event.screenY}`
  if (mouse && mouse !== now) pick(event)
  mouse = now
}
</script>

<template>
  <section class="slant">
    <div class="inner">
      <SectionHead title="One model, four results." line="You get a Java record, a database table, REST endpoints and a form in the browser. Pick a field to follow it." more="/guide/" about="how it works" />

      <div ref="stage" class="stage show" @pointermove="move" @pointerleave="mouse = undefined" @click="pick">
        <fieldset class="model">
          <legend class="visually-hidden">A model, and what each part of it becomes</legend>
          <p class="name">product.as</p>
          <div class="night">
            <ProductModel />
            <div class="makes">
              <p v-for="(text, name) in MAKES" :id="`model-${name}`" :key="name" :data-makes="name">{{ text }}</p>
            </div>
          </div>
        </fieldset>

        <div class="results" aria-hidden="true">
          <div>
            <p class="name"><b>Java</b> Product.java</p>
            <div class="lines">
              <span v-for="part in PARTS" :key="part.name" :data-part="part.name">{{ part.record }}</span>
            </div>
          </div>
          <div>
            <p class="name"><b>Database</b> PostgreSQL</p>
            <div class="lines">
              <span v-for="part in PARTS" :key="part.name" :data-part="part.name">{{ part.table }}</span>
            </div>
          </div>
          <div>
            <p class="name"><b>Endpoint</b> REST</p>
            <div class="lines">
              <span v-for="part in PARTS" :key="part.name" :data-part="part.name">{{ part.request }}</span>
              <span v-for="[name, text] in ANSWER" :key="`answer-${name}`" class="answer" :data-part="name">{{ text }}</span>
            </div>
          </div>
          <div>
            <p class="name"><b>Form</b> in the browser</p>
            <div class="ui ui-frame form">
              <b class="ui-title" data-part="Product">Product</b>
              <MockField data-part="name" label="Name" required value="Darjeeling First Flush" />
              <MockField data-part="code" label="Code" required value="BL-007" />
              <MockField data-part="price" label="Price" required number prefix="€" value="13.40" />
              <MockField data-part="stock" label="In stock" required number value="48" />
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.stage {
  --lit: var(--vp-c-brand-1);
  --glow: 18%;

  display: grid;
  gap: 32px;
}
.dark .stage {
  --glow: 28%;
}
.stage > * {
  min-width: 0;
}
.name {
  margin: 0 0 8px;
  color: var(--vp-c-text-2);
  font-family: var(--vp-font-family-mono);
  font-size: 13px;
  line-height: 24px;
}
.name b {
  margin-right: 6px;
  color: var(--vp-c-brand-1);
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 740;
}
.model {
  margin: 0;
  padding: 0;
  border: 0;
}
.model .night {
  --lit: var(--vp-c-brand-1);
}
.model :deep([class*='language-']) {
  border: 1px solid var(--vp-c-divider);
  border-bottom: 0;
  border-radius: 10px 10px 0 0;
  background: var(--vp-c-bg);
  overflow: hidden;
}
.model :deep(pre) {
  padding: 10px 0;
}
.model :deep(pre code) {
  padding: 0;
  line-height: 21px;
}
.model :deep(.part) {
  display: block;
  position: relative;
  padding: 5px 16px 5px 13px;
  border-left: 3px solid transparent;
}
.model :deep(label.part) {
  cursor: pointer;
}
.model :deep(input) {
  position: absolute;
  opacity: 0;
  pointer-events: none;
}
.model :deep(.part:has(:checked)) {
  border-left-color: var(--lit);
  background: color-mix(in srgb, var(--lit) 22%, transparent);
}
.model :deep(.part:has(:focus-visible)) {
  outline: 2px solid var(--lit);
  outline-offset: -2px;
}
.makes {
  padding: 11px 16px 12px;
  border: 1px solid var(--vp-c-divider);
  border-top-color: var(--lit);
  border-radius: 0 0 10px 10px;
  background: var(--vp-c-bg);
}
.makes p {
  display: none;
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
}
.results {
  display: grid;
  gap: 26px 28px;
}
.results > div {
  min-width: 0;
}
.lines {
  padding: 10px 0;
  border: 1px solid var(--vp-c-divider);
  border-radius: 10px;
  background: var(--vp-c-bg);
  font-family: var(--vp-font-family-mono);
  font-size: 13px;
  line-height: 30px;
  overflow: hidden;
}
.lines span {
  display: block;
  padding: 0 16px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: pre;
}
.answer {
  background: color-mix(in srgb, #f5a623 16%, var(--vp-c-bg));
}
.form {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px 18px 18px;
}
.form .ui-title {
  align-self: start;
}
[data-part] {
  transition:
    background-color 0.2s,
    box-shadow 0.2s;
}
.form [data-part] {
  border-radius: 3px;
}

/* The choice lights up all sides, by the state of the radio buttons alone. */
.stage:has([value='Product']:checked) [data-makes='Product'],
.stage:has([value='id']:checked) [data-makes='id'],
.stage:has([value='name']:checked) [data-makes='name'],
.stage:has([value='code']:checked) [data-makes='code'],
.stage:has([value='price']:checked) [data-makes='price'],
.stage:has([value='stock']:checked) [data-makes='stock'] {
  display: block;
}
.stage:has([value='Product']:checked) [data-part='Product'],
.stage:has([value='id']:checked) [data-part='id'],
.stage:has([value='name']:checked) [data-part='name'],
.stage:has([value='code']:checked) [data-part='code'],
.stage:has([value='price']:checked) [data-part='price'],
.stage:has([value='stock']:checked) [data-part='stock'] {
  --lit-bg: color-mix(in srgb, var(--lit) var(--glow), var(--vp-c-bg));

  background-color: var(--lit-bg);
  box-shadow: inset 3px 0 var(--lit);
  font-weight: 600;
}
.stage:has([value='Product']:checked) .form [data-part='Product'],
.stage:has([value='name']:checked) .form [data-part='name'],
.stage:has([value='code']:checked) .form [data-part='code'],
.stage:has([value='price']:checked) .form [data-part='price'],
.stage:has([value='stock']:checked) .form [data-part='stock'] {
  background-color: color-mix(in srgb, var(--lit) var(--glow), var(--ui-bg));
  box-shadow: 0 0 0 6px color-mix(in srgb, var(--lit) var(--glow), var(--ui-bg));
  font-weight: inherit;
}
.stage:has([value='Product']:checked) .form .ui-title {
  font-weight: 700;
}
@media (min-width: 640px) {
  .results {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (min-width: 1080px) {
  .stage {
    grid-template-columns: minmax(0, 5fr) minmax(0, 8fr);
    gap: 48px;
    align-items: start;
  }
}
@media (prefers-reduced-motion: reduce) {
  [data-part] {
    transition: none;
  }
}
</style>
