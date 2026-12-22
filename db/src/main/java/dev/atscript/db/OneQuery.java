package dev.atscript.db;

import dev.atscript.query.QueryUrl;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The query string of a read by key: the {@code $} controls in the query language, and beside them
 * {@code field=value} pairs as forms have them. A value may hold any character ({@code code=a)b}), so
 * it ends at the next {@code &}; a control ends where the query language ends it.
 */
record OneQuery(String controls, String fields) {
  static OneQuery split(String query) {
    List<String> controls = new ArrayList<>();
    List<String> fields = new ArrayList<>();
    String text = query == null ? "" : query;
    for (int at = 0; at < text.length(); ) {
      int amp = text.indexOf('&', at);
      String part = text.substring(at, amp < 0 ? text.length() : amp);
      boolean control = part.startsWith("$") || part.startsWith("%24");
      if (control && groups(part)) {
        Iterator<String> segments = QueryUrl.splitUrlSegments(text.substring(at)).iterator();
        part = segments.next();
      }
      if (!part.isEmpty()) {
        (control ? controls : fields).add(part);
      }
      at += part.length() + 1;
    }
    return new OneQuery(String.join("&", controls), String.join("&", fields));
  }

  private static boolean groups(String part) {
    return part.indexOf('(') >= 0 || part.indexOf(')') >= 0 || part.indexOf('\'') >= 0;
  }
}
