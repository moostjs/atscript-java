package dev.atscript.db;

import dev.atscript.AtJson;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Where the access to tables differs from the TypeScript controllers on purpose. */
public final class Differences {
  private static final String OUTSIDE = "ARBAC_ROW_OUT_OF_SCOPE";

  private static final String REFERENCE = "ARBAC_REFERENCE_OUT_OF_SCOPE";

  /** What TypeScript says when it takes the rules of related rows for a {@code $select} of the client. */
  private static final Pattern OWN_SELECT =
      Pattern.compile("Cannot select \"(.+)\" — navigation path");

  private Differences() {}

  /** {@code expected} and {@code got}: the status and the body, with its keys in order. */
  public static boolean meant(
      AtTable table, String method, String at, Object sent, String expected, String got) {
    String was = expected.substring(0, 3);
    String is = got.substring(0, 3);
    Map<String, Object> before = body(expected);
    Map<String, Object> now = body(got);
    String said = String.valueOf(before.get("message"));
    Object code = before.get("code");
    String url = URLDecoder.decode(at.replace("+", "%2B"), StandardCharsets.UTF_8);

    if (method.equals("GET") && was.equals("200") && is.equals("400")) {
      // What both refuse without rules: to exclude every field of related rows, which TypeScript
      // forgets when the rules name the fields to show; and to compare what an inner level counts
      // with something else.
      String told = String.valueOf(now.get("message"));
      return told.equals("it excludes every field") && url.matches(".*\\$with=.*\\(.*\\$select=-.*")
          || url.contains("$from=") && told.startsWith("Invalid filter value for ");
    }
    if (at.equals("/meta")) {
      // Without a bean that makes vectors, Java does not offer to search by them.
      String told = expected.replace("\"vector\",\"threshold\",", "");
      // Who may do nothing with the rows is told all fields, those the application computes too.
      // Of the others those are left out that the rule for /meta itself hides.
      return told.equals(got)
          || told.contains("\"crud\":{}")
              && (told.length() < got.length()
                  ? table.host().names().size() > 0
                  : fields(before).containsAll(fields(now)));
    }
    if (method.equals("GET") && was.equals("200") && is.equals("200")) {
      return rows(table, null, AtJson.parse(expected.substring(4)), AtJson.parse(got.substring(4)), url);
    }
    if (method.equals("GET") && was.equals("500")) {
      // A $select that both names and excludes fields, for related rows.
      return is.equals("400") && said.startsWith("Invalid projection: cannot mix ");
    }
    if (method.equals("GET") && was.equals("400")) {
      Matcher select = OWN_SELECT.matcher(said);
      if (select.matches()) {
        // The client did not ask for that: Java leaves the field out, and answers.
        String asked = "\\$select=[^&]*\\b" + Pattern.quote(select.group(1)) + "\\b";
        return !Pattern.compile(asked).matcher(url).find()
            && (is.equals("200") || is.equals("404") || !said.equals(now.get("message")));
      }
      if ("UNKNOWN_FIELD".equals(code) && (error(now).equals("NAVIGATION_PATH") || error(now).equals("RELATION_NOT_FILTERABLE"))) {
        // A relation the client may see, in a place where only fields can be: TypeScript tells how it is
        // used only if the request loads it too. (A hidden one is unknown in both: that it is not told
        // of here is what the rest of the test is for.)
        return true;
      }
      if ("UNKNOWN_FIELD".equals(code) && "UNKNOWN_FIELD".equals(now.get("code"))) {
        // Of two unknown fields, one inside the other, the other one is named.
        return field(now).startsWith(field(before) + ".");
      }
      if (said.equals("Query params do not match any primary key or unique index")) {
        // Of a request that is wrong in two ways, the other one is told.
        return "ARBAC_CONTROL_NOT_ALLOWED".equals(now.get("code"));
      }
      if (said.startsWith("Cannot bucket ")) {
        // (the same)
        return String.valueOf(now.get("message")).startsWith("Invalid filter value for ");
      }
      // TypeScript lists only relations it had to look at for another reason.
      return "UNKNOWN_RELATION".equals(code)
          && code.equals(now.get("code"))
          && names(now).containsAll(names(before));
    }
    if (method.equals("GET") && was.equals("403")) {
      if (said.contains("$with")) {
        // A $with that is too deep as well.
        return String.valueOf(now.get("message")).startsWith("$with nests at most ");
      }
      // The same rules taken for a $select of the client, which another rule forbids.
      return said.equals("Control \"$select\" is not allowed for your role")
          && (is.equals("200") || is.equals("400"))
          && url.contains("$with=")
          && !url.contains("($select");
    }
    if (method.equals("PATCH") || method.equals("PUT")) {
      if ("VERSION_MISMATCH".equals(code) && code.equals(now.get("code"))) {
        // Java does not tell a version the rules hide.
        return !now.containsKey("currentVersion");
      }
      if (method.equals("PATCH") && is.equals("400") && "NOT_FOUND".equals(now.get("code"))) {
        // A patch that does not say which row it is about.
        return String.valueOf(now.get("message")).startsWith("Missing primary key field ");
      }
      if (was.equals("404") || REFERENCE.equals(code)) {
        // A row there is not, or that is or refers to one out of reach, that also lacks a field the user may not set.
        return is.equals("400") && String.valueOf(now.get("message")).contains("got undefined");
      }
      // Both refuse a key that is null or to be counted up; TypeScript drops another part of the row.
      return was.equals("400") && is.equals("400") && said.contains("Expected ")
          && String.valueOf(now.get("message")).contains("Expected ")
          && AtJson.write(sent).matches("(?s).*:(null|\\{\"\\$(inc|mul)\").*");
    }
    if (method.equals("DELETE")) {
      // A rule about a field that only the view has: TypeScript looks first whether there is a row.
      return was.equals("404") && OUTSIDE.equals(now.get("code")) && table.entry() != null;
    }
    if (method.equals("POST")) {
      if (REFERENCE.equals(code) && code.equals(now.get("code"))) {
        // Of two references to rows out of reach, the other one is named.
        return true;
      }
      if (OUTSIDE.equals(code) || REFERENCE.equals(code)) {
        // A row that also lacks a field the user may not set; or one that TypeScript cannot check
        // before the write, and Java can: it is all right.
        return is.equals("400") && String.valueOf(now.get("message")).contains("got undefined")
            || is.equals("400") && String.valueOf(now.get("message")).startsWith("onConflict \"ignore\" cannot ")
            || is.equals("201") && at.contains("$onConflict=ignore");
      }
      // A row out of reach whose key is taken: where TypeScript cannot check a row before the write,
      // it tells of the key. (That Java refuses no row wrongly is seen where the key is free.)
      return was.equals("409") && OUTSIDE.equals(now.get("code"));
    }
    return false;
  }

  /**
   * Whether rows differ only in what TypeScript gets wrong when the rules name the fields to show: of
   * related rows it leaves out the primary key, and shows the field they are joined by; and it gives
   * all fields there are to see when nothing but a key is left to select.
   */
  private static boolean rows(
      AtTable table, AtTable.Relation from, Object expected, Object got, String url) {
    if (expected instanceof List<?> all && got instanceof List<?> now) {
      return all.size() == now.size()
          && IntStream.range(0, all.size())
              .allMatch(i -> rows(table, from, all.get(i), now.get(i), url));
    }
    if (!(expected instanceof Map<?, ?> before) || !(got instanceof Map<?, ?> now)) {
      return expected == null && got == null;
    }
    if (from == null && before.containsKey("data") && now.containsKey("data")) {
      return rows(table, null, before.get("data"), now.get("data"), url);
    }
    Set<Object> names = new HashSet<>(before.keySet());
    names.addAll(now.keySet());
    for (Object name : names) {
      AtTable.Relation relation = table.relationNamed((String) name);
      if (relation != null && before.containsKey(name) && now.containsKey(name)) {
        if (!rows(table.related(relation), relation, before.get(name), now.get(name), url)) {
          return false;
        }
      } else if (!now.containsKey(name)) {
        boolean joined = from != null && from.remote().contains(name);
        boolean unasked =
            from == null && url.contains("$select=") && table.primaryKey().containsAll(now.keySet());
        if (!joined && !unasked) {
          return false;
        }
      } else if (!before.containsKey(name)) {
        if (from == null || !table.primaryKey().contains(name)) {
          return false;
        }
      } else if (!Values.canonical(before.get(name)).equals(Values.canonical(now.get(name)))) {
        return false;
      }
    }
    return true;
  }

  private static Set<?> fields(Map<String, Object> meta) {
    return meta.get("fields") instanceof Map<?, ?> fields ? fields.keySet() : Set.of();
  }

  /** The relations a refusal says there are. */
  private static List<String> names(Map<String, Object> body) {
    String text = String.valueOf(body.get("message"));
    String list = text.substring(text.indexOf(": ") + 2);
    return list.equals("(none)") ? List.of() : List.of(list.split(", "));
  }

  private static String error(Map<String, Object> body) {
    return body.get("errors") instanceof List<?> errors && errors.get(0) instanceof Map<?, ?> first
        ? String.valueOf(first.get("code"))
        : "";
  }

  private static String field(Map<String, Object> body) {
    return body.get("errors") instanceof List<?> errors && errors.get(0) instanceof Map<?, ?> first
        ? String.valueOf(first.get("path"))
        : "";
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> body(String answer) {
    return AtJson.parse(answer.substring(4)) instanceof Map<?, ?> map
        ? (Map<String, Object>) map
        : Map.of();
  }
}
