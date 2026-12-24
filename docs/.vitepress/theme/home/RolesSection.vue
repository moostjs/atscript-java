<script setup lang="ts">
import SectionHead from './SectionHead.vue'
import Roles from './snippets/roles.md'

const PEOPLE = [
  ['admin', 'Ann', 'admin'],
  ['sales', 'Sam', 'sales'],
  ['warehouse', 'Wim', 'warehouse'],
] as const
/** As in the demo application. */
const TEAS = [
  ['Darjeeling First Flush', '13.40', '7.37', 48],
  ['Pai Mu Tan', '9.40', '5.17', 42],
  ['Sencha', '6.50', '3.58', 34],
  ['Gunpowder', '4.20', '2.31', 24],
  ['Chamomile', '3.60', '1.98', 47],
] as const
</script>

<template>
  <section class="slant night">
    <div class="inner roles">
      <SectionHead
        title="Choose what each role can see."
        line="You declare the roles in Java. What a role may not see never leaves the server. Pick a person to compare."
        more="/access/"
        about="roles"
      />
      <div class="split show">
        <fieldset>
          <legend class="visually-hidden">Who looks at the table</legend>
          <label v-for="[role, name, label] in PEOPLE" :key="role">
            <input type="radio" name="role" :value="role" :checked="role === 'sales'" autocomplete="off" />
            <b>{{ name }}</b> {{ label }}
          </label>
          <div class="code"><Roles /></div>
        </fieldset>
        <div class="ui ui-frame" aria-hidden="true">
          <div class="bar">
            <b class="ui-title">Products</b>
            <span class="ui-btn add">+ New</span>
          </div>
          <table class="ui-table">
            <thead>
              <tr>
                <th class="tick"></th>
                <th>Name</th>
                <th class="num price">Price</th>
                <th class="num cost">We pay</th>
                <th class="num">In stock</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="([name, price, cost, stock], i) in TEAS" :key="name">
                <td class="tick">
                  <span class="ui-btn quiet open">Open</span>
                  <i class="ui-icon menu"></i>
                  <div v-if="i === 0" class="ui-menu">
                    <b>Restock</b><span>Open</span><span class="add">Delete</span><span class="add">Stop selling</span>
                  </div>
                </td>
                <td>{{ name }}</td>
                <td class="num price">€{{ price }}</td>
                <td class="num cost">€{{ cost }}</td>
                <td class="num">{{ stock }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.home .night {
  padding-block: 92px 88px;
}
.home .night::before {
  background: #23184d;
}
.split {
  align-items: center;
}
fieldset {
  min-width: 0;
  margin: 0;
  padding: 0;
  border: 0;
}
label {
  display: inline-flex;
  gap: 7px;
  margin: 0 10px 12px 0;
  padding: 9px 18px;
  border: 1px solid var(--vp-c-divider);
  border-radius: 999px;
  color: var(--vp-c-text-2);
  font-size: 15px;
  cursor: pointer;
}
label b {
  color: var(--vp-c-text-1);
}
label:has(:checked) {
  border-color: #f5a623;
  background: #f5a623;
  color: #1c1638;
}
label:has(:checked) b {
  color: #1c1638;
}
label:has(:focus-visible) {
  outline: 2px solid #fff;
  outline-offset: 3px;
}
input {
  position: absolute;
  opacity: 0;
  pointer-events: none;
}
.code {
  border: 1px solid var(--vp-c-divider);
  border-radius: 10px;
  background: var(--vp-c-bg);
  overflow: hidden;
}
.code :deep(pre) {
  padding: 8px 0;
}
.code :deep(pre code) {
  padding: 0;
  font-size: 13px;
}
.code :deep(.part) {
  display: block;
  padding: 7px 16px 7px 13px;
  border-left: 3px solid transparent;
  transition: background-color 0.2s;
}
.roles:has([value='admin']:checked) :deep(.part:nth-child(1)),
.roles:has([value='sales']:checked) :deep(.part:nth-child(2)),
.roles:has([value='warehouse']:checked) :deep(.part:nth-child(3)) {
  border-left-color: #f5a623;
  background: rgba(245, 166, 35, 0.16);
}
.ui {
  overflow: hidden;
}
.bar {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 70px;
  padding: 14px 16px;
}
.bar .ui-title {
  margin-right: auto;
}
.tick {
  position: relative;
  width: 5.6em;
}
.tick .ui-menu {
  position: absolute;
  z-index: 1;
  top: calc(100% - 6px);
  left: 14px;
  min-width: 9.5em;
  padding: 4px 0;
}
.open {
  height: 2.1em;
  border: 1px solid var(--ui-line);
}
.roles:not(:has([value='sales']:checked)) .open,
.roles:has([value='sales']:checked) :is(.cost, .add, .menu, .ui-menu),
.roles:has([value='warehouse']:checked) :is(.cost, .price, .add) {
  display: none;
}
@media (max-width: 479px) {
  label {
    margin-right: 6px;
    padding: 8px 12px;
    font-size: 13.5px;
  }
  .ui-table :is(th, td) {
    padding: 0 6px;
  }
  .tick {
    width: 0;
  }
  .open {
    padding: 0 0.7em;
  }
}
@media (max-width: 374px) {
  .ui-table :is(th, td) {
    padding: 0 3px;
  }
}
</style>
