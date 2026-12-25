package dev.atscript.auth;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the CBOR of passkeys: whole numbers as {@code Long}, {@code byte[]}, texts, lists, maps with
 * numbers or texts as keys, true, false and null. All else is refused: tags, floats, lengths left open, a
 * key twice, numbers above 2^53-1 and nesting deeper than 8, as is input that ends early.
 */
final class Cbor {
  /** (the deepest real one has 5) */
  private static final int MAX_DEPTH = 8;

  private static final long MAX_NUMBER = (1L << 53) - 1;

  private final byte[] bytes;
  private int at;

  /** @param at where the first item begins */
  Cbor(byte[] bytes, int at) {
    this.bytes = bytes;
    this.at = at;
  }

  /** The one item that the bytes consist of. */
  static Object read(byte[] bytes) {
    Cbor reader = new Cbor(bytes, 0);
    Object value = reader.next();
    if (reader.end() != bytes.length) {
      throw broken();
    }
    return value;
  }

  Object next() {
    return item(0);
  }

  /** Where the item read last ends. */
  int end() {
    return at;
  }

  private Object item(int depth) {
    if (depth > MAX_DEPTH) {
      throw broken();
    }
    int head = (int) number(1);
    if (head == 0xf4 || head == 0xf5) {
      return head == 0xf5;
    }
    if (head == 0xf6) {
      return null;
    }
    long count = count(head & 0x1f);
    switch (head >> 5) {
      case 0:
        return count;
      case 1:
        return -1 - count;
      case 2:
        return take(count);
      case 3:
        return text(take(count));
      case 4:
        // (every item takes a byte: a count that is not true ends with the input)
        List<Object> list = new ArrayList<>();
        for (long i = 0; i < count; i++) {
          list.add(item(depth + 1));
        }
        return list;
      case 5:
        Map<Object, Object> map = new HashMap<>();
        for (long i = 0; i < count; i++) {
          Object key = item(depth + 1);
          if (!(key instanceof Long || key instanceof String) || map.containsKey(key)) {
            throw broken();
          }
          map.put(key, item(depth + 1));
        }
        return map;
      default:
        throw broken();
    }
  }

  /** The number in the head of an item: its value, or its length. */
  private long count(int info) {
    if (info < 24) {
      return info;
    }
    if (info > 27) {
      throw broken();
    }
    long value = number(1 << (info - 24));
    if (value < 0 || value > MAX_NUMBER) {
      throw broken();
    }
    return value;
  }

  private long number(int length) {
    long out = 0;
    for (byte one : take(length)) {
      out = out << 8 | one & 0xff;
    }
    return out;
  }

  private byte[] take(long length) {
    if (length > bytes.length - at) {
      throw broken();
    }
    int from = at;
    at += (int) length;
    return Arrays.copyOfRange(bytes, from, at);
  }

  /** Bytes as a text, if they are UTF-8. */
  static String text(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) {
      throw broken();
    }
  }

  private static UserException broken() {
    return PasskeyCheck.refused("format");
  }
}
