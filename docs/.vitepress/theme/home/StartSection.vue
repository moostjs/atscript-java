<template>
  <section class="slant night">
    <div class="inner">
      <h2>Start with your first table.</h2>
      <div>
        <a href="/guide/quick-start">Quick start</a>
        <a href="/guide/demo">Run the demo</a>
      </div>
    </div>
  </section>
</template>

<style scoped>
.home .night {
  padding-block: 112px 96px;
}
/* Down to the footer. */
.home .night::before {
  --end: 0px;

  background: #471aec;
}
.inner {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 28px 48px;
}
.inner > div {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
}
a {
  padding: 15px 28px;
  border-radius: 999px;
  background: #fff;
  color: #1c1638;
  font-family: var(--font-display);
  font-stretch: 110%;
  font-size: 18px;
  font-weight: 740;
}
a:hover {
  background: #e4dcff;
}
</style>
