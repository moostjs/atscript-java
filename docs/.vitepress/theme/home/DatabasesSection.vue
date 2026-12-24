<script setup lang="ts">
import mongodb from './icons/mongodb.svg'
import mysql from './icons/mysql.svg'
import postgres from './icons/postgres.svg'
import sqlite from './icons/sqlite.svg'
import SectionHead from './SectionHead.vue'

/** With the logo as a mask, in the colour of the brand. */
const DATABASES = [
  ['PostgreSQL', postgres, '#336791'],
  ['MySQL', mysql, '#00758f'],
  ['SQLite', sqlite, '#0f80cc'],
  ['MongoDB', mongodb, '#0b8a3e'],
] as const
</script>

<template>
  <section>
    <div class="inner">
      <SectionHead
        title="The same answer from four databases."
        line="Use the same models and requests on each. A command creates and changes the tables, so you write no migration scripts."
        more="/tables/databases"
        about="databases"
      />
      <div class="flow show">
        <p class="end mono">/api/products/query?<b>stock&lt;50</b></p>
        <ul>
          <li v-for="[name, logo, colour] in DATABASES" :key="name">
            <i
              ><i
                :style="{
                  background: colour,
                  mask: `url(${JSON.stringify(logo)}) center / contain no-repeat`,
                }"
              ></i></i
            >{{ name }}
          </li>
        </ul>
        <p class="end mono answer">[{ <b>"id": 7</b>, "stock": 48, … }]</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.flow {
  --line: 2px solid var(--vp-c-brand-1);

  display: grid;
  justify-items: center;
  gap: 24px;
}
.end {
  position: relative;
  margin: 0;
  padding: 13px 20px;
  border-radius: 10px;
  background: var(--vp-c-brand-soft);
  font-size: 14px;
  line-height: 1.5;
  text-align: center;
  overflow-wrap: anywhere;
}
.end b {
  color: var(--vp-c-brand-1);
}
.answer {
  background: #f5a623;
  color: #1c1638;
}
.answer b {
  color: inherit;
}
/* From the request to the databases, and from them to the answer. */
.end::after {
  content: '';
  position: absolute;
  top: 100%;
  left: calc(50% - 1px);
  height: 24px;
  border-left: var(--line);
}
.answer::after {
  top: auto;
  bottom: 100%;
}
ul {
  position: relative;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 20px 28px;
  margin: 0;
  padding: 20px;
  border: var(--line);
  border-radius: 16px;
  list-style: none;
}
li {
  position: relative;
  display: grid;
  justify-items: center;
  gap: 10px;
  margin: 0;
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 720;
}
li > i {
  display: grid;
  place-items: center;
  width: 92px;
  height: 92px;
  border: 1px solid var(--vp-c-divider);
  border-radius: 22px;
  background: #fff;
  box-shadow: 0 14px 30px -18px rgba(35, 20, 90, 0.45);
}
li i i {
  width: 60px;
  height: 60px;
}
@media (max-width: 359px) {
  .end {
    font-size: 13px;
  }
}
/* With room for a line to each of the four. */
@media (min-width: 640px) {
  .flow {
    gap: 56px;
  }
  ul {
    grid-template-columns: repeat(4, 1fr);
    gap: 0;
    justify-self: stretch;
    padding: 0;
    border: 0;
  }
  li {
    padding-bottom: 8px;
  }
  li > i {
    width: 108px;
    height: 108px;
    border-radius: 24px;
  }
  li i i {
    width: 72px;
    height: 72px;
  }
  li::before,
  li::after {
    content: '';
    position: absolute;
    left: calc(50% - 1px);
    height: 28px;
    border-left: var(--line);
  }
  .end::after {
    height: 28px;
  }
  li::before {
    bottom: 100%;
  }
  li::after {
    top: 100%;
  }
  ul::before,
  ul::after {
    content: '';
    position: absolute;
    left: calc(12.5% - 1px);
    right: calc(12.5% - 1px);
    bottom: calc(100% + 28px);
    border-top: var(--line);
  }
  ul::after {
    top: calc(100% + 28px);
    bottom: auto;
  }
}
</style>
