---
outline: deep
---

# Records and Validation

Every exported interface of an `.as` file becomes a Java record with a constant `TYPE` that validates, parses and describes it. Validation gives the same errors, with the same paths, messages and codes, as the TypeScript validator.

## From a model to a record

```atscript
export interface Customer {
    @meta.id
    id: number.int
    @meta.label 'Name'
    @expect.minLength 2
    name: string
    email: string.email
    city?: string
    level: 'basic' | 'gold'
}
```

```java
Customer customer = Customer.TYPE.parseJson(json);

customer.name();                                   // "Ann"
customer.city();                                   // null: it is optional
customer.level() == Customer.Level.GOLD;           // true
customer.toMap();                                  // {id=1, name=Ann, email=ann@example.com, level=gold}
```

If the JSON is `{"id": 1, "name": "A", "email": "x", "level": "gold"}`, `parseJson` throws a `ValidationException`, and its `errors()` are:

```
name: Expected minimum length of 2 characters, got 1 characters
email: Invalid email format.
```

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

Text with a format, such as `string.email`, `string.uuid` or `string.day`, is a `String` too, and checked when it is parsed. `string.day` is a calendar day that exists, as `2026-12-31`: `LocalDate.parse(booking.day())` reads it, and `toString()` of a `LocalDate` writes it.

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

What some of them do with `{"name": "Ann"}`, or with a customer who has a `color` too:

| Options | Result |
| --- | --- |
| `DEFAULT` | errors for `id`, `email` and `level`, which are missing |
| `DEFAULT.partial(Partial.TOP)` | no error: right for a change of some fields |
| `DEFAULT.errorLimit(1)` | only the first error |
| `DEFAULT`, with `color` | `color: Unexpected property` |
| `DEFAULT.unknownProps(UnknownProps.STRIP)`, with `color` | no error, and `color` is taken out of the map |

The model can say it for one object, whatever the options say: `@expect.unknownProps 'strip'`, `'ignore'` or `'error'` above an interface, or above a field with an object. It is for data of another program that adds fields as it likes, while the rest stays strict: see [Unknown fields of one object](https://atscript.dev/packages/typescript/validation-rules#unknown-fields). With `'ignore'` the fields stay, and the record of that type has them in `others`, a map of plain JSON values: whoever reads a record and stores it again loses nothing. A table has a column for each field, so above a table `'ignore'` fails the build; above an object with `@db.json` it is fine.

### Check without changing the data {#check-only}

`'strip'` removes fields from the map you pass in, whether it stands in the options or in the model. To ask only whether the data is valid, add `checkOnly()`:

```java
Validator check = Booking.TYPE.node().validator(ValidatorOptions.DEFAULT.checkOnly());
if (!check.isValid(value)) { … } // value is as it was
```

Fields that would be removed pass and stay. If you give `unknownProps` too, it wins over `@expect.unknownProps` in the model, at every level.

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

An export to CSV with the labels of the model as its first line:

```java
@GetMapping(path = "/api/customers.csv", produces = "text/csv")
String export() {
  List<String> fields = List.of("name", "email", "city");
  String head = fields.stream()
      .map(field -> label(Customer.TYPE.node().prop(field), field))
      .collect(Collectors.joining(";"));
  return customers.find(Map.of()).stream()
      .map(Customer::toMap)
      .map(row -> fields.stream()
          .map(field -> Objects.toString(row.get(field), ""))
          .collect(Collectors.joining(";")))
      .collect(Collectors.joining("\n", head + "\n", "\n"));
}

private static String label(AtNode field, String name) {
  return field.meta("meta.label") instanceof String label ? label : name;
}
```

## Messages in other languages

A `Translator` bean gives labels, validation messages, action names and refusals in the language of `Accept-Language`. `Translator.of` takes them from maps: a text of the model is found by itself, a built-in message by its code:

```java
@Bean
Translator translator() {
  return Translator.of("en", Map.of(
      "de", Map.of(
          "Name", "Name des Kunden",                       // a text of a model
          "Cancel", "Stornieren",                          // the label of an action
          "Shipped already", "Schon verschickt",           // the reason of a refusal
          "MIN_LENGTH", "Mindestens {min} Zeichen")));     // a message of the validator, by its code
}
```

With `Accept-Language: de`, a name that is too short is answered with `name: Mindestens 2 Zeichen`. The `message` of the whole answer repeats its first error, in the same language.

## See also

- [JSON Schema and OpenAPI](/models/openapi)
- [What is Atscript for Java](/guide/)
