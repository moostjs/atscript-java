<script setup lang="ts">
import CoverageSection from './CoverageSection.vue'
import DatabasesSection from './DatabasesSection.vue'
import ErrorsSection from './ErrorsSection.vue'
import HeroSection from './HeroSection.vue'
import RolesSection from './RolesSection.vue'
import ServersSection from './ServersSection.vue'
import SignInSection from './SignInSection.vue'
import StageSection from './StageSection.vue'
import StartSection from './StartSection.vue'
import TableSection from './TableSection.vue'
import ToolsSection from './ToolsSection.vue'
import WorkflowSection from './WorkflowSection.vue'
import './home.css'
import './mock.css'
</script>

<template>
  <div class="home">
    <HeroSection />
    <StageSection />
    <TableSection />
    <ErrorsSection />
    <RolesSection />
    <WorkflowSection />
    <SignInSection />
    <DatabasesSection />
    <ServersSection />
    <ToolsSection />
    <CoverageSection />
    <StartSection />
  </div>
</template>
