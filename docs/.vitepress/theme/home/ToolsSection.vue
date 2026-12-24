<script setup lang="ts">
import SectionHead from './SectionHead.vue'
</script>

<template>
  <section>
    <div class="inner split">
      <SectionHead
        title="No Node to install."
        line="Your build fetches the tools. What runs is plain Java."
        more="/guide/node"
        about="Node and npm for Java developers"
      />
      <div class="night terminal">
        <p><i>$</i> git clone https://github.com/moostjs/atscript-java-demo.git</p>
        <p><i>$</i> cd atscript-java-demo</p>
        <p><i>$</i> ./gradlew bootRun</p>
        <p class="out">Started Teahouse</p>
        <ul>
          <li><b>JDK 17+</b> you have it</li>
          <li><b>Gradle or Maven</b> as always</li>
          <li><b>Node</b> fetched by the build</li>
        </ul>
      </div>
    </div>
  </section>
</template>

<style scoped>
.terminal {
  padding: 22px 24px;
  border-radius: 12px;
  background: #1b1240;
  font-family: var(--vp-font-family-mono);
  font-size: 14px;
}
p {
  margin: 0;
  line-height: 1.9;
  overflow-wrap: anywhere;
}
i {
  margin-right: 6px;
  color: #f5a623;
  font-style: normal;
}
.out {
  color: #9be08a;
}
ul {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 28px;
  margin: 18px 0 0;
  padding: 16px 0 0;
  border-top: 1px solid var(--vp-c-divider);
  list-style: none;
  color: var(--vp-c-text-2);
  font-family: var(--vp-font-family-base);
}
li {
  margin: 0;
}
li b {
  color: var(--vp-c-text-1);
}
li::before {
  content: '✓' / '';
  margin-right: 7px;
  color: #9be08a;
  font-weight: 700;
}
</style>
