<script setup lang="ts">
import teahouse from './icons/teahouse.svg'
import SectionHead from './SectionHead.vue'

/** What sam sees on the first page of the demo application. */
const PAGES = ['Dashboard', 'Orders', 'Products', 'Customers', 'Categories']
const TILES = [
  ['Open orders', 4],
  ['Shipped orders', 19],
  ['Products below 40 packs', 3],
] as const
const SALES = [
  ['Black', 826],
  ['Oolong', 763],
  ['Green', 499],
  ['White', 393],
  ['Herbal', 167],
] as const
</script>

<template>
  <section>
    <div class="inner">
      <SectionHead
        title="Run a whole app yourself."
        line="The demo is the back office of a small tea trader, with tables, roles and a workflow. A JDK is all you need."
        more="/guide/demo"
        about="the demo application"
      />
      <div class="show run">
        <div class="night terminal">
          <p><i>$</i> git clone https://github.com/moostjs/<wbr /><span>atscript-java-demo.git</span></p>
          <p><i>$</i> cd atscript-java-demo</p>
          <p><i>$</i> ./gradlew bootRun</p>
          <p class="out">Started Teahouse</p>
          <ul>
            <li>JDK 17+</li>
            <li>Gradle or Maven</li>
            <li>No database server</li>
          </ul>
        </div>
        <div class="ui ui-frame" aria-hidden="true">
          <p class="address"><span>localhost:8080</span></p>
          <div class="app">
            <div class="side">
              <b><img :src="teahouse" alt="" />Teahouse</b>
              <span v-for="page in PAGES" :key="page">{{ page }}</span>
            </div>
            <div class="page">
              <b class="ui-title">Good day, sam</b>
              <div class="tiles">
                <div v-for="[label, value] in TILES" :key="label" class="card">
                  {{ label }}<b>{{ value }}</b>
                </div>
              </div>
              <div class="card">
                <b>Sales by category</b>
                <p v-for="[name, value] in SALES" :key="name">
                  {{ name }}<span><i :style="{ '--part': value / SALES[0][1] }"></i>€{{ value }}</span>
                </p>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.run {
  --gap: 32px;

  display: grid;
  gap: var(--gap);
}
.run > * {
  min-width: 0;
}
.terminal {
  position: relative;
  padding: 22px 24px;
  border-radius: 12px;
  background: #1b1240;
  font-family: var(--vp-font-family-mono);
  font-size: 13px;
}
.terminal p {
  margin: 0;
  line-height: 2;
  overflow-wrap: anywhere;
}
.terminal span {
  white-space: nowrap;
}
.terminal i {
  margin-right: 6px;
  color: #f5a623;
  font-style: normal;
}
.terminal .out {
  color: #9be08a;
}
ul {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 24px;
  margin: 18px 0 0;
  padding: 16px 0 0;
  border-top: 1px solid var(--vp-c-divider);
  list-style: none;
  font-family: var(--vp-font-family-base);
  font-size: 14px;
  font-weight: 600;
}
li {
  margin: 0;
}
li::before {
  content: '✓' / '';
  margin-right: 7px;
  color: #9be08a;
  font-weight: 700;
}
/* From the last command to the application. */
.terminal::after {
  content: '';
  position: absolute;
  top: 100%;
  left: calc(50% - 1px);
  height: var(--gap);
  border: 0 solid #471aec;
  border-left-width: 2px;
}
.dark .terminal::after {
  border-color: #ae99fc;
}

/* The application */
.ui {
  overflow: hidden;
}
.ui p {
  margin: 0;
}
.address {
  padding: 9px 14px;
  border-bottom: 1px solid var(--ui-line);
  background: var(--ui-head);
}
.address span {
  display: block;
  max-width: 260px;
  margin: 0 auto;
  padding: 3px 12px;
  border: 1px solid var(--ui-line);
  border-radius: 999px;
  background: var(--ui-bg);
  font-size: 12px;
  text-align: center;
}
.app {
  display: flex;
}
.side {
  display: none;
}
.page {
  flex: 1;
  display: grid;
  gap: 14px;
  min-width: 0;
  padding: 18px;
  background: var(--ui-head);
}
.card {
  padding: 14px;
  border: 1px solid var(--ui-line);
  border-radius: 6px;
  background: var(--ui-bg);
}
.tiles {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.tiles .card {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 10px 12px;
  font-size: 12px;
  line-height: 1.35;
}
.tiles b {
  margin-top: 4px;
  font-size: 26px;
  line-height: 1.2;
}
.card p {
  display: grid;
  grid-template-columns: 4.4em minmax(0, 1fr);
  align-items: center;
  margin-top: 9px;
}
.card p span {
  display: flex;
  align-items: center;
  gap: 8px;
}
.card p i {
  width: calc((100% - 4em) * var(--part));
  height: 16px;
  border-radius: 0 4px 4px 0;
  background: #2a78d6;
}
.dark .card p i {
  background: #3987e5;
}
@media (min-width: 560px) {
  .side {
    display: grid;
    align-content: start;
    gap: 3px;
    width: 150px;
    padding: 14px 10px;
    border-right: 1px solid var(--ui-line);
  }
  .side > * {
    padding: 6px 10px;
  }
  .side b {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 6px;
  }
  .side img {
    width: 22px;
    height: 22px;
  }
  .side b + span {
    border-radius: 6px;
    background: color-mix(in srgb, var(--ui-primary) 12%, transparent);
    color: var(--ui-link);
    font-weight: 600;
  }
}
@media (min-width: 1080px) {
  .run {
    --gap: 48px;

    grid-template-columns: minmax(0, 10fr) minmax(0, 11fr);
    align-items: center;
  }
  .terminal::after {
    top: calc(50% - 1px);
    left: 100%;
    width: var(--gap);
    height: 0;
    border-width: 2px 0 0;
  }
}
</style>
