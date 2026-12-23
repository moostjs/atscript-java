import { AsPresetEntry } from '@atscript/java/presets'

@db.table 'as_presets'
export interface TablePreset extends AsPresetEntry {}
