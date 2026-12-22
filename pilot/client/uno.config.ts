import { allShortcuts, asPresetVunor, mergeVunorShortcuts } from '@atscript/ui-styles'
import { defineConfig } from 'unocss'
import { vunorShortcuts } from 'vunor/theme'

export default defineConfig({
  presets: [...asPresetVunor()],
  shortcuts: [vunorShortcuts(mergeVunorShortcuts([allShortcuts]))],
}) as any
