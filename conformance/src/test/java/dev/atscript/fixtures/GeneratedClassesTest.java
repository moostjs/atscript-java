package dev.atscript.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtEnum;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.ValidationException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class GeneratedClassesTest {
  private static final String ORDER =
      """
      {"id":"123e4567-e89b-12d3-a456-426614174000","email":"ann@example.com","title":"Desk",
       "quantity":2,"price":"1200.50","views":"9223372036854775807","status":"placed","note":null,
       "payment":{"kind":"card","last4":"1234"},"tags":["a"],"agreed":true}
      """;

  @Test
  void readsAnOrder() {
    Order order = Order.TYPE.parseJson(ORDER);
    assertEquals(new BigDecimal("1200.50"), order.price());
    assertEquals(Long.MAX_VALUE, order.views());
    assertEquals(Order.Status.PLACED, order.status());
    assertEquals("placed", ((AtEnum) order.status()).value());
    assertNull(order.shipTo());
    CardPayment card = assertInstanceOf(CardPayment.class, order.payment());
    assertEquals("card", card.kind());
    assertEquals(new CardPayment("1234"), card);
  }

  @Test
  void writesDecimalsWithoutExponents() {
    Order order = Order.TYPE.parseJson(ORDER.replace("1200.50", "1000"));
    Map<String, Object> json = order.toMap();
    assertEquals("1000", json.get("price"));
    assertEquals("9223372036854775807", json.get("views"));
    assertEquals(order, Order.TYPE.parse(json));
  }

  @Test
  void refusesAnInvalidValue() {
    ValidationException e =
        assertThrows(
            ValidationException.class, () -> Order.TYPE.parseJson(ORDER.replace("Desk", "D")));
    assertEquals("title: Too short", e.getMessage());
  }

  @Test
  void refusesANumberALongCannotHold() {
    assertThrows(
        ValidationException.class,
        () -> Order.TYPE.parseJson(ORDER.replace("\"quantity\":2", "\"quantity\":1e30")));
  }

  @Test
  void findsTheTypeOfAClass() {
    assertEquals(Order.TYPE, AtType.of(Order.class));
    assertNull(AtType.of(String.class));
  }

  /** Every valid value of the corpus, through its class and back. */
  @Test
  void roundTrips() throws Exception {
    int values = 0;
    int classes = 0;
    Map<?, ?> files = (Map<?, ?>) AtJson.parse(Files.readString(Path.of("golden/all/validate.json")));
    for (Map.Entry<?, ?> file : files.entrySet()) {
      for (Map.Entry<?, ?> entry : ((Map<?, ?>) file.getValue()).entrySet()) {
        AtType<?> type = generated((String) file.getKey(), (String) entry.getKey());
        if (type == null) {
          continue;
        }
        classes++;
        AtNode node = AtscriptModels.GRAPH.type((String) file.getKey(), (String) entry.getKey());
        assertEquals(node, type.node());
        for (Object item : (List<?>) entry.getValue()) {
          Object value = ((Map<?, ?>) item).get("value");
          // (only what the default options accept: a class has no place for missing properties)
          if (!node.validator().isValid(value) || tooLarge(value)) {
            continue;
          }
          Object bound = type.parse(value);
          Object json = bound instanceof AtModel model ? model.toMap() : enumValue(bound);
          assertEquals(sorted(value), sorted(json), file.getKey() + "#" + entry.getKey());
          assertEquals(bound, type.parse(json));
          values++;
        }
      }
    }
    assertTrue(classes > 25 && values > 200, classes + " classes, " + values + " values");
    System.out.println(classes + " classes, " + values + " values");
  }

  private static AtType<?> generated(String file, String name) {
    String dir = file.substring(0, file.lastIndexOf('/') + 1).replace('/', '.');
    try {
      return AtType.of(Class.forName("dev.atscript.fixtures." + dir + name));
    } catch (ClassNotFoundException e) {
      return null;
    }
  }

  private static Object enumValue(Object item) throws ReflectiveOperationException {
    return item.getClass().getMethod("value").invoke(item);
  }

  /** Whole numbers beyond a Java long are refused by the classes. */
  private static boolean tooLarge(Object value) {
    if (value instanceof Map<?, ?> map) {
      return map.values().stream().anyMatch(GeneratedClassesTest::tooLarge);
    }
    if (value instanceof List<?> list) {
      return list.stream().anyMatch(GeneratedClassesTest::tooLarge);
    }
    return value instanceof Number n && Math.abs(n.doubleValue()) >= 0x1p63;
  }

  /**
   * JSON with sorted keys. A class does not tell a missing optional property from null, so nulls are
   * left out (a required one that got lost fails to parse again); a leading + has no meaning.
   */
  private static String sorted(Object value) {
    if (value instanceof Map<?, ?> map) {
      Map<String, String> out = new TreeMap<>();
      map.forEach(
          (key, item) -> {
            if (item != null) {
              out.put((String) key, sorted(item));
            }
          });
      return out.toString();
    }
    if (value instanceof List<?> list) {
      return list.stream().map(GeneratedClassesTest::sorted).toList().toString();
    }
    return AtJson.write(value instanceof String s && s.matches("\\+\\d.*") ? s.substring(1) : value);
  }
}
