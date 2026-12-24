<script setup lang="ts">
import CodePane from './CodePane.vue'
import SectionHead from './SectionHead.vue'
import Controller from './snippets/controller.md'

/** The parts of the drawing with a number, in the order of reading. */
const PARTS = ['Search', 'Filters by field type', 'Saved views', 'Sorting', 'Your own actions']
/** As in the demo application. */
const TEAS = [
  ['Darjeeling First Flush', 'BL-007', 'India', '13.40', 48],
  ['Pai Mu Tan', 'WH-016', 'China', '9.40', 42],
  ['Sencha', 'GR-001', 'Japan', '6.50', 34],
  ['Gunpowder', 'GR-004', 'China', '4.20', 24],
] as const
</script>

<template>
  <section>
    <div class="inner">
      <div class="split">
        <SectionHead
          title="One class serves a whole table."
          line="Extend one controller, and the browser can read, write, filter and sort the rows. Your own Java methods become actions in the table."
          more="/tables/"
          about="tables"
        />
        <CodePane file="ProductController.java"><Controller /></CodePane>
      </div>

      <div class="show">
        <div class="ui ui-frame" aria-hidden="true">
          <div class="toolbar">
            <span class="ui-input search" data-no="1"><span class="ui-muted">Search</span></span>
            <span class="ui-filter" data-no="2">
              <b>In stock</b><span><i class="ui-tag">&lt;50 <i class="ui-icon close"></i></i></span>
            </span>
            <span class="ui-btn quiet views" data-no="3">Running low&nbsp;<i class="ui-icon down"></i></span>
            <span class="ui-btn">+ New</span>
          </div>
          <table class="ui-table">
            <thead>
              <tr>
                <th class="tick"></th>
                <th>Name<i class="ui-icon down"></i></th>
                <th class="narrow">Code<i class="ui-icon down"></i></th>
                <th class="narrow">Origin<i class="ui-icon down"></i></th>
                <th class="num sorted"><span data-no="4">Price ↓</span></th>
                <th class="num">In stock</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="([name, code, origin, price, stock], i) in TEAS" :key="code" :class="{ on: i === 0 }">
                <td class="tick">
                  <i class="ui-icon menu"></i>
                  <div v-if="i === 0" class="ui-menu" data-no="5"><b>Restock</b><span>Open</span></div>
                </td>
                <td>{{ name }}</td>
                <td class="narrow">{{ code }}</td>
                <td class="narrow">{{ origin }}</td>
                <td class="num">€{{ price }}</td>
                <td class="num">{{ stock }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <ol>
          <li v-for="title in PARTS" :key="title">{{ title }}</li>
        </ol>
      </div>
    </div>
  </section>
</template>

<style scoped>
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 14px 20px;
  padding: 18px;
}
.search {
  width: 200px;
}
.views {
  margin-left: auto;
}
.tick {
  position: relative;
  width: 3.6em;
}
.tick .ui-menu {
  position: absolute;
  z-index: 1;
  top: calc(100% - 6px);
  left: 14px;
  min-width: 9.5em;
  padding: 4px 0;
}
.sorted {
  color: var(--ui-link) !important;
}
/* The numbers of the list below, on the parts they explain. */
[data-no] {
  position: relative;
  overflow: visible;
}
[data-no]::after,
li::before {
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--vp-c-brand-1);
  color: var(--vp-c-bg);
  font-family: var(--vp-font-family-base);
  font-size: 12px;
  font-weight: 700;
  line-height: 1;
}
[data-no]::after {
  content: attr(data-no);
  position: absolute;
  z-index: 1;
  top: -11px;
  left: -11px;
}
th [data-no]::after {
  top: -2px;
  left: -30px;
}
ol {
  counter-reset: part;
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 12px 24px;
  margin: 24px 0 0;
  padding: 0;
  list-style: none;
}
li {
  display: flex;
  align-items: center;
  gap: 9px;
  margin: 0;
  counter-increment: part;
  font-size: 14.5px;
  font-weight: 600;
}
li::before {
  content: counter(part);
  flex: none;
}
@media (max-width: 767px) {
  .narrow {
    display: none;
  }
  .views {
    margin-left: 0;
  }
  ol {
    display: grid;
    grid-template-columns: 1fr 1fr;
  }
  li {
    font-size: 13px;
  }
  li:last-child {
    grid-column: 1 / -1;
  }
}
</style>
