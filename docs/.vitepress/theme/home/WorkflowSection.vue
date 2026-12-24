<script setup lang="ts">
import CodePane from './CodePane.vue'
import MockField from './MockField.vue'
import SectionHead from './SectionHead.vue'
import FlowCode from './snippets/flow.md'
</script>

<template>
  <section>
    <div class="inner">
      <div class="split">
        <SectionHead
          title="Workflows that wait for an answer."
          line="An order or an approval in several steps, each a Java method. It can wait for days and go on from a link in an email."
          more="/workflows/"
          about="workflows"
        />
        <CodePane file="NewOrder.java"><FlowCode /></CodePane>
      </div>
      <div class="steps show" aria-hidden="true">
        <div class="step">
          <p>customer</p>
          <div class="ui ui-frame">
            <b class="ui-title">Who is it for?</b>
            <MockField label="Customer" required value="The Copper Kettle" icon="close" />
            <span class="ui-btn">Next</span>
          </div>
        </div>
        <div class="step">
          <p>products</p>
          <div class="ui ui-frame">
            <b class="ui-title">What do they want?</b>
            <MockField label="Product" required value="Dong Ding" icon="close" />
            <MockField label="Quantity" required number value="40" />
            <span class="ui-btn">Next</span>
          </div>
        </div>
        <div class="step">
          <p>confirm</p>
          <div class="ui ui-frame">
            <b class="ui-title">Is that right?</b>
            <span>40 × Dong Ding: € 624.00</span>
            <span class="ui-link">Change the products</span>
            <span class="ui-btn">Place the order</span>
          </div>
        </div>
        <div class="step wait">
          <p>ask <span>waits up to 3 days</span></p>
          <div class="mail">
            <b>Please approve an order for The Copper Kettle</b>
            <u>Open the link</u>
          </div>
        </div>
        <div class="step">
          <p>place</p>
          <div class="ui ui-frame">
            <span class="message">Order 61 for The Copper Kettle is placed.</span>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.steps {
  display: grid;
  gap: 26px;
}
.step > p {
  position: relative;
  margin: 0 0 12px;
  font-family: var(--vp-font-family-mono);
  font-size: 14px;
  font-weight: 600;
}
.step > p span {
  margin-left: 8px;
  color: #8a5300;
  font-size: 12.5px;
}
.dark .step > p span {
  color: #f9c25f;
}
.step .ui,
.mail {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
}
.step .ui-btn {
  align-self: end;
}
.mail {
  border-radius: 10px;
  background: #f5a623;
  color: #1c1638;
  font-size: 14px;
  line-height: 1.45;
}
.mail b {
  font-size: 15.5px;
}
.steps .ui-title {
  font-size: 1.25em;
}
.message {
  padding: 0.7em 0.9em;
  border: 1px solid #a9c9a2;
  border-radius: var(--ui-radius);
  background: #d9e8d5;
  color: #23451c;
}
.dark .message {
  border-color: #3c5a35;
  background: #24331f;
  color: #cfe5c9;
}
@media (min-width: 560px) and (max-width: 1079px) {
  .steps {
    grid-template-columns: 1fr 1fr;
  }
}
@media (min-width: 1080px) {
  .steps {
    --gap: clamp(12px, 1.6vw, 20px);

    grid-template-columns: repeat(5, minmax(0, 1fr));
    gap: var(--gap);
    align-items: start;
  }
  /* The way of an order, from step to step. */
  .step > p {
    padding-top: 30px;
  }
  .step > p::before {
    content: '';
    position: absolute;
    z-index: 1;
    top: 8px;
    left: 0;
    width: 14px;
    height: 14px;
    border-radius: 50%;
    background: var(--vp-c-brand-1);
  }
  .step:not(:last-child) > p::after {
    content: '';
    position: absolute;
    top: 14px;
    left: 14px;
    width: calc(100% - 14px + var(--gap));
    border-top: 2px solid var(--vp-c-brand-1);
  }
  .wait > p::before {
    background: #f5a623;
  }
  .wait:not(:last-child) > p::after {
    border-top: 2px dashed #f5a623;
  }
}
</style>
