---
outline: deep
---

# Records and Validation

Every exported interface of an `.as` file becomes a Java record with a constant `TYPE` that validates, parses and describes it. Validation gives the same errors, with the same paths, messages and codes, as the TypeScript validator.

## How Atscript types map to Java

| Atscript | Java |
| --- | --- |
| `string` | `String` |
| `number` | `double` |
| `number.int`, `number.timestamp` | `long` |
| `number.int.int32` and smaller | `int` |
| `decimal` | `BigDecimal` |
| `long` | `long` |
| `boolean` | `boolean` |
| literal union (`'a' \| 'b'`) | enum |
| object written in place | nested record |
| union of interfaces | sealed interface |
| array | `List` |
| optional property | the boxed type, `@Nullable` |

In JSON, `decimal` and `long` values are text, as everywhere in Atscript.

## Parsing and validating

```java
Booking booking = Booking.TYPE.parseJson(json);   // throws ValidationException
List<ValidationError> errors = Booking.TYPE.validator().validate(value);
Map<String, Object> plain = booking.toMap();
```

`parse` takes plain JSON values (`Map`, `List`, `String`, `Number`, `Boolean`). `ValidatorOptions` changes the rules: `partial(TOP)` or `partial(DEEP)` lets required properties be missing, `unknownProps(STRIP)` removes unknown ones, `errorLimit(n)` sets how many errors are collected (10 by default), `skip(paths)` leaves properties out.

```java
Booking.TYPE.node().validator(ValidatorOptions.DEFAULT.unknownProps(UnknownProps.STRIP));
```

`Normalizer.normalize(node, value)` applies `@normalize.*` annotations.

## Records as request bodies in Spring

A generated record works as `@RequestBody` and as a return value. The starter validates it while it is read; an invalid body is answered with 400 and `{"message", "statusCode", "errors": [{"path", "message"}]}`, which Atscript forms show beside their fields. Throw `ValidationException` for a check of your own:

```java
@PostMapping("/api/bookings")
Booking create(@RequestBody Booking booking) {
  if (taken(booking.email())) {
    throw new ValidationException(List.of(ValidationError.of("email", "Already booked")));
  }
  return store(booking);
}
```

An endpoint that returns `Booking.TYPE.node()` gives the browser the type to build a form from.

## Metadata

Every annotation of the model can be read at run time, for example to label a column of an export. `Booking.TYPE.node()` is the type itself, `prop("email")` one of its properties, and `meta("meta.label")` the value of an annotation, or null when there is none:

```java
Object label = Booking.TYPE.node().prop("email").meta("meta.label");
```

## Messages in other languages

A `Translator` bean gives labels, validation messages, action names and refusals in the language of `Accept-Language`. `Translator.of("en", Map.of("de", Map.of("Customers", "Kunden", "MIN_LENGTH", "Mindestens {min} Zeichen")))` takes them from maps: a text of the model is found by itself, a built-in message by its code.

## See also

- [JSON Schema and OpenAPI](/models/openapi)
- [What is Atscript for Java](/guide/)
