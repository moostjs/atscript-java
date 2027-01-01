# models (generated records, validation, translation)

Each exported interface becomes a record in the package of the build plugin, with a constant `TYPE`. Syntax of `.as` files: skill `moostjs/atscript`.

```java
Customer customer = Customer.TYPE.parseJson(json);          // or ValidationException
customer.level() == Customer.Level.GOLD;                    // 'basic' | 'gold' is an enum
Map<String, Object> plain = customer.toMap();               // JSON values
List<ValidationError> errors = Customer.TYPE.validator().validate(map);
Object label = Customer.TYPE.node().prop("email").meta("meta.label");   // null if there is none
```

## Types

| Atscript | Java |
| --- | --- |
| `number` | `double` |
| `number.int`, `number.timestamp`, `long` | `long` (a timestamp is in milliseconds) |
| `number.int.int32` and smaller | `int` |
| `decimal` | `BigDecimal` |
| `string.email`, `string.uuid`, `string.day`, … | `String`, checked when parsed. A day: `LocalDate.parse(value)`, and `toString()` back |
| `'a' \| 'b'` | enum; `value()` has the text |
| object in place, union of interfaces, array | nested record, sealed interface, `List` |
| optional | the boxed type, null when missing |

## Rules

| # | Rule |
| --- | --- |
| 1 | For whole numbers write `number.int`: a plain `number` is a `double`. |
| 2 | In JSON `decimal` and `long` are text: `"4.75"`, not `4.75`. |
| 3 | The constructor of a record checks nothing. What reads JSON does: `parse`, `parseJson`, `@RequestBody`, and each write of a table. |
| 4 | Do not add Bean Validation or `@Valid` for a model: a record as `@RequestBody` is validated while it is read, and answered with 400 and `errors` with paths, which forms show at their fields. |
| 5 | For a check of your own throw `new ValidationException(List.of(ValidationError.of("email", "Already booked")))`: the same 400. |
| 6 | An unknown property is an error by default. `ValidatorOptions.DEFAULT.unknownProps(UnknownProps.STRIP)` removes it from the map that was passed in. To only ask, add `.checkOnly()`: the map is never changed, and `unknownProps`, if given, wins over the model. `@expect.unknownProps 'strip'` in the model does so for one object, whatever the options say; with `'ignore'` the field stays, and the record of that type has it in the component `others` (`Map<String, Object>`). Above a table `'ignore'` fails the build; on an object with `@db.json` it is fine. |
| 7 | To check a change of some fields: `.partial(Partial.TOP)`, or `DEEP`. By default 10 errors are collected: `.errorLimit(n)`. |
| 8 | Options go to `X.TYPE.node().validator(options)`; `X.TYPE.validator()` has the default ones. |
| 9 | `Normalizer.normalize(node, value)` applies `@normalize.*` where you validate yourself. |
| 10 | A field named like a Java keyword gets a `_` at the end in the record. In maps and filters it keeps the name of the model. |

An endpoint that returns `Booking.TYPE.node()` gives the browser the type to build a form from.

## Other languages

One bean serves labels, validation messages, actions, refusals, workflow and sign-in forms, by `Accept-Language`:

```java
@Bean
Translator translator() {
  return Translator.of("en", Map.of("de", Map.of(
      "Name", "Name des Kunden",                       // a text of a model, by itself
      "Shipped already", "Schon verschickt",           // the reason of a refusal
      "MIN_LENGTH", "Mindestens {min} Zeichen")));     // a message of the library, by its code
}
```

`Map.of` ends at ten pairs: load texts from files for more. Codes: skill `moostjs/atscript-db` (i18n). A changed text in the model loses its translation.

See also: https://java.atscript.dev/models/ , JSON Schema of a type: [presets-openapi.md](presets-openapi.md)
