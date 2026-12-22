package dev.atscript.db;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HexFormat;
import java.util.List;

/** A point as PostGIS writes it: EWKB in hex. */
final class GeoPoint {
  private static final int POINT = 1;
  private static final int HAS_SRID = 0x20000000;

  private GeoPoint() {}

  /** {@code [longitude, latitude]}. */
  static List<Object> parse(String hex) {
    ByteBuffer in = ByteBuffer.wrap(HexFormat.of().parseHex(hex));
    in.order(in.get() == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    int type = in.getInt();
    if ((type & ~HAS_SRID) != POINT) {
      throw new IllegalArgumentException("Not a point: " + hex);
    }
    if ((type & HAS_SRID) != 0) {
      in.getInt();
    }
    return List.of(Numbers.number(in.getDouble()), Numbers.number(in.getDouble()));
  }
}
