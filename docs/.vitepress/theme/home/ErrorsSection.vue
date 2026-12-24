<script setup lang="ts">
import MockField from './MockField.vue'
import SectionHead from './SectionHead.vue'
import Rule from './snippets/rule.md'
</script>

<template>
  <section class="slant">
    <div class="inner">
      <SectionHead
        title="Each error shows at its field."
        line="The generated record checks each request. The answer names the field and the reason, and the form shows it there."
        more="/models/"
        about="records and validation"
      />
      <ol class="show">
        <li>
          <p>The rule</p>
          <div class="box"><Rule /></div>
        </li>
        <li>
          <p>The request</p>
          <div class="box mono">
            <span>POST /api/products</span>
            <span>{ <em>"code": "green"</em>, … }</span>
          </div>
        </li>
        <li>
          <p>The answer</p>
          <div class="box mono">
            <span class="status">400</span>
            <span>"path": <em>"code"</em>,</span>
            <span>"message": <em>"Write it like GR-001"</em></span>
          </div>
        </li>
        <li>
          <p>The form</p>
          <div class="ui ui-frame" aria-hidden="true">
            <MockField label="Code" required value="green" error="Write it like GR-001" />
          </div>
        </li>
      </ol>
    </div>
  </section>
</template>

<style scoped>
ol {
  display: grid;
  gap: 24px;
  padding: 0;
  list-style: none;
}
li {
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  margin: 0;
}
li > p {
  margin: 0 0 10px;
  color: var(--vp-c-brand-1);
  font-family: var(--font-display);
  font-size: 16px;
  font-weight: 740;
}
.box,
.ui {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  min-height: 128px;
  padding: 16px 18px;
  border: 1px solid var(--vp-c-divider);
  border-radius: 10px;
  background: var(--vp-c-bg);
}
.box {
  font-size: 13.5px;
  line-height: 1.75;
}
.box :deep(pre) {
  padding: 0;
}
.box :deep(pre code) {
  padding: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.box span {
  overflow-wrap: anywhere;
}
em {
  font-style: normal;
  font-weight: 600;
  color: var(--vp-c-brand-1);
}
.status {
  color: #b4232c;
  font-weight: 700;
}
.dark .status {
  color: #ff9c9c;
}
@media (min-width: 640px) and (max-width: 1079px) {
  ol {
    grid-template-columns: 1fr 1fr;
  }
}
@media (min-width: 1080px) {
  ol {
    grid-template-columns: 1.45fr 1.15fr 1.15fr 1fr;
    gap: 40px;
  }
  li + li::before {
    content: '';
    position: absolute;
    top: calc(50% + 16px);
    left: -40px;
    width: 40px;
    border-top: 2px solid var(--vp-c-brand-1);
  }
  li + li::after {
    content: '';
    position: absolute;
    top: calc(50% + 12px);
    left: -12px;
    border: 5px solid transparent;
    border-left: 8px solid var(--vp-c-brand-1);
  }
}
</style>
