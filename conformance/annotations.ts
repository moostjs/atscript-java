import { AnnotationSpec, type TAtscriptPlugin } from '@atscript/core'

/** Annotations of the kinds plugins add: references, repeated ones, several arguments. */
export const testAnnotations: TAtscriptPlugin = {
  name: 'conformance-annotations',
  config: () => ({
    annotations: {
      test: {
        ref: new AnnotationSpec({ argument: { name: 'target', type: 'ref' } }),
        note: new AnnotationSpec({
          multiple: true,
          mergeStrategy: 'append',
          argument: [
            { name: 'text', type: 'string' },
            { name: 'weight', type: 'number', optional: true },
          ],
        }),
      },
    },
  }),
}
