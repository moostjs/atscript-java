<script setup lang="ts">
import CodePane from './CodePane.vue'
import MockField from './MockField.vue'
import SectionHead from './SectionHead.vue'
import FactorsCode from './snippets/factors.md'
</script>

<template>
  <section class="slant">
    <div class="inner split">
      <div>
        <SectionHead
          title="Sign-in is included."
          line="Passwords, second factors, password reset and invitations are ready, with their forms. You override methods to set your own rules."
          more="/users/"
          about="users and sign-in"
        />
        <CodePane class="show" file="SignIn.java"><FactorsCode /></CodePane>
      </div>
      <div class="fan" aria-hidden="true">
        <div class="ui ui-frame">
          <b class="ui-title">Forgot your password?</b>
          <MockField label="Email" value="wim@teahouse.example" />
          <span class="ui-btn">Send me a link</span>
        </div>
        <div class="ui ui-frame">
          <b class="ui-title">Sign in</b>
          <MockField label="Username" value="ann" />
          <MockField label="Password" value="••••••••••" />
          <span class="ui-btn">Sign in</span>
        </div>
        <div class="ui ui-frame">
          <b class="ui-title">Enter the verification code</b>
          <MockField label="Verification code" value="482913" focus />
          <span class="ui-btn">Verify</span>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.fan {
  display: grid;
  gap: 18px;
}
.ui {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
}
.ui-btn {
  align-self: end;
}
.ui:nth-child(1) .ui-btn {
  align-self: start;
}
@media (max-width: 639px) {
  .ui:nth-child(1) {
    display: none;
  }
}
@media (min-width: 640px) {
  .fan {
    grid-template-columns: repeat(12, 1fr);
    grid-template-rows: auto auto;
    padding: 12px 0;
  }
  .ui {
    grid-row: 1;
    align-self: center;
  }
  .ui:nth-child(1) {
    grid-column: 1 / 6;
    rotate: -5deg;
    translate: 0 -104px;
  }
  .ui:nth-child(2) {
    z-index: 1;
    grid-column: 4 / 10;
    translate: 0 70px;
  }
  .ui:nth-child(3) {
    grid-column: 8 / 13;
    rotate: 5deg;
    translate: 0 -104px;
  }
  .fan {
    min-height: 450px;
  }
}
/* Below the code: the tilted forms stay clear of it. */
@media (min-width: 640px) and (max-width: 1079px) {
  .fan {
    margin-block: 24px -44px;
  }
}
</style>
