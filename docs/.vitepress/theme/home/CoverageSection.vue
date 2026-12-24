<script setup lang="ts">
const PARTS = [
  ['Models', '/models/', ['Generated records and enums', 'JSON Schema and OpenAPI', 'Translated labels and errors', 'Exact decimals', 'Unions as sealed interfaces']],
  ['Tables', '/tables/', ['Related rows, nested writes', 'Views, groups and totals', 'Text, geo and vector search', 'Version checks', 'Saved presets']],
  ['Workflows', '/workflows/', ['Loops and conditions', 'Actions inside forms', 'Links in emails', 'States in a token or a table', 'Errors at a field']],
  ['Users', '/users/', ['Passwords and lockout', 'App, email and text codes', 'Trusted devices', 'Sessions to look at and end', 'Roles by row and field']],
] as const
</script>

<template>
  <section class="slant">
    <div class="inner">
      <h2>What else you get.</h2>
      <div class="lists show">
        <div v-for="[title, href, items] in PARTS" :key="title">
          <h3>{{ title }}</h3>
          <ul>
            <li v-for="item in items" :key="item">{{ item }}</li>
          </ul>
          <p class="links"><a :href="href">See all<span class="visually-hidden"> about {{ title }}</span></a></p>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.lists {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(230px, 100%), 1fr));
  gap: 30px 32px;
}
h3 {
  padding-bottom: 10px;
  border-bottom: 3px solid var(--vp-c-brand-1);
  font-size: 21px;
  font-weight: 760;
}
ul {
  margin: 12px 0;
  padding: 0;
  list-style: none;
}
li {
  margin: 0;
  font-size: 15.5px;
  line-height: 1.95;
}
.links {
  margin: 0;
  font-size: 15px;
}
</style>
