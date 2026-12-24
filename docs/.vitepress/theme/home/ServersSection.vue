<script setup lang="ts">
import SectionHead from './SectionHead.vue'
</script>

<template>
  <section class="slant">
    <div class="inner split">
      <SectionHead
        title="Java and TypeScript, side by side."
        line="A Spring Boot app and a TypeScript server on Moost answer alike. They can share models, a database and the browser code."
        more="/guide/#what-each-part-covers"
        about="what there is"
      />
      <div class="picture">
        <p class="wide"><a href="https://ui.atscript.dev">Atscript UI</a> tables and forms</p>
        <div class="pair">
          <p class="java"><img src="/logo.svg" alt="" />Spring Boot</p>
          <p class="ts"><b aria-hidden="true">TS</b>Moost</p>
        </div>
        <p class="wide data">One database, one set of <code>.as</code> files</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.picture {
  display: grid;
  gap: 34px;
  max-width: 620px;
  width: 100%;
  margin-inline: auto;
}
.picture p {
  position: relative;
  margin: 0;
  border-radius: 12px;
  font-family: var(--font-display);
  font-weight: 700;
  text-align: center;
}
.wide {
  padding: 18px 20px;
  background: var(--vp-c-bg);
  border: 1px solid var(--vp-c-divider);
  font-size: 17px;
}
.wide a {
  color: var(--vp-c-brand-1);
}
.data {
  background: #471aec;
  border-color: #471aec;
  color: #fff;
}
.data code {
  font-family: var(--vp-font-family-mono);
}
.pair {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 34px;
}
.pair p {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding: 24px 12px;
  background: var(--vp-c-bg);
  border: 2px solid var(--vp-c-brand-1);
  font-size: 20px;
}
.pair :is(img, b) {
  width: 76px;
  height: 76px;
}
.ts b {
  display: grid;
  place-items: end;
  padding: 4px 8px;
  border-radius: 10px;
  background: #2f6fb7;
  color: #fff;
  font-size: 32px;
  line-height: 1.1;
}
/* From the browser to a server, and on to the database. */
.pair p::before,
.pair p::after {
  content: '';
  position: absolute;
  left: 50%;
  height: 34px;
  border-left: 2px solid var(--vp-c-brand-1);
}
.pair p::before {
  bottom: calc(100% + 1px);
}
.pair p::after {
  top: calc(100% + 1px);
}
</style>
