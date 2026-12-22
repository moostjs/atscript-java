package dev.atscript;

import java.util.Map;

/** A value of a generated class. */
public interface AtModel {
  /** The value as plain JSON values, in the shape its {@code .as} type describes. */
  Map<String, Object> toMap();
}
