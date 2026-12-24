# @atscript/java

Generates Java records, table layouts and JSON Schemas from [Atscript](https://atscript.dev) models, for the `dev.atscript` libraries and Spring Boot.

```sh
npm install --save-dev @atscript/java @atscript/core @atscript/typescript
```

The Gradle plugin `dev.atscript` and `dev.atscript:atscript-maven-plugin` run it as a part of the build. By hand:

```sh
npx atscript-java --package com.acme.models --out build/generated/java --resources build/generated/resources
```

It reads the `atscript.config` of the project. The database adapter in its `db` entry decides which database the tables are laid out for.

`@atscript/java/presets` has the model of saved table presets, to make a table of:

```atscript
import { AsPresetEntry } from '@atscript/java/presets'

@db.table 'as_presets'
export interface TablePreset extends AsPresetEntry {}
```

`@atscript/java/workflow-states` has the one of workflows that wait, `AsWfStateRecord`.

Documentation: [java.atscript.dev](https://java.atscript.dev)
