<script setup lang="ts">
import SectionHead from './SectionHead.vue'

const DATABASES = ['PostgreSQL', 'MySQL', 'SQLite', 'MongoDB']
</script>

<template>
  <section>
    <div class="inner">
      <SectionHead
        title="Four databases, one answer."
        line="The same models and requests. No migration scripts to write."
        more="/tables/databases"
        about="databases"
      />
      <div class="flow show">
        <p class="end mono">/orders/query?<b>total&gt;=500</b></p>
        <ul>
          <li v-for="name in DATABASES" :key="name">
            <svg viewBox="0 0 96 84" aria-hidden="true">
              <path d="M4 16v52c0 8 20 14 44 14s44-6 44-14V16z" fill="#471aec" />
              <path d="M4 33c0 8 20 14 44 14s44-6 44-14M4 51c0 8 20 14 44 14s44-6 44-14" fill="none" stroke="#8163ed" stroke-width="2" />
              <ellipse cx="48" cy="16" rx="44" ry="14" fill="#8163ed" />
            </svg>
            {{ name }}
          </li>
        </ul>
        <p class="end mono answer">[{ <b>"id": 62</b>, "total": "580.00" }]</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.flow {
  display: grid;
  justify-items: center;
  gap: 22px;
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
ul {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 20px 44px;
  margin: 0;
  padding: 0;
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
svg {
  width: 84px;
}
/* From the request to any of the four, and from it to the answer. */
@media (min-width: 640px) {
  .flow {
    --line: 2px solid var(--vp-c-brand-1);

    gap: 56px;
  }
  ul {
    grid-template-columns: repeat(4, 1fr);
    gap: 0;
    justify-self: stretch;
  }
  li::before,
  li::after,
  .end::after {
    content: '';
    position: absolute;
    left: 50%;
    height: 28px;
    border-left: var(--line);
  }
  li::before {
    bottom: 100%;
  }
  li::after {
    top: 100%;
  }
  .end::after {
    top: 100%;
  }
  .answer::after {
    top: auto;
    bottom: 100%;
  }
  ul {
    position: relative;
  }
  ul::before,
  ul::after {
    content: '';
    position: absolute;
    left: 12.5%;
    right: 12.5%;
    bottom: calc(100% + 28px);
    border-top: var(--line);
  }
  ul::after {
    top: calc(100% + 28px);
    bottom: auto;
  }
}
</style>
