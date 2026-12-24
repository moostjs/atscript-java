package dev.atscript.db;

import dev.atscript.AtJson;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Where the access to tables differs from the TypeScript controllers on purpose. */
public final class Differences {
  private static final String OUTSIDE = "ARBAC_ROW_OUT_OF_SCOPE";

  private static final String REFERENCE = "ARBAC_REFERENCE_OUT_OF_SCOPE";

  /** What a {@code $select} for related rows leaves out. */
  private static final Pattern LEFT_OUT = Pattern.compile("\\(\\$select=((?:-[^,&()]+,?)+)");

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
          || url.contains("$from=") && told.startsWith("Invalid filter value for ")
          // Of a view the rules show nothing but a field computed from hidden ones: TypeScript then
          // gives all the others.
          || told.equals("it excludes every field")
              && table.view()
              && table.primaryKey().isEmpty()
              && !url.contains("$select=");
    }
    if (at.equals("/meta")) {
      // Without a bean that makes vectors, Java does not offer to search by them.
      String told = expected.replace("\"vector\",\"threshold\",", "");
      // Who may do nothing with the rows is told all fields, those the application computes too.
      // Of the others those are left out that the rule for /meta itself hides.
      // Nor does it offer the places a search found something at to who may not search.
      return told.equals(got)
          || got.contains("\"searchable\":false") && told.replace("\"snippet\",", "").equals(got)
          || told.matches("(?s).*\"crud\":\\{(\"remove\":\\[\\])?\\}.*")
              && (fields(before).containsAll(fields(now)) || table.host().names().size() > 0);
    }
    if (method.equals("GET") && was.equals("200") && is.equals("200")) {
      // The field related rows are joined by, which the client leaves out: where the rules name the
      // fields to show, TypeScript gives it all the same.
      Set<Object> out = new HashSet<>();
      Matcher select = LEFT_OUT.matcher(url);
      while (select.find()) {
        for (String name : select.group(1).split(",")) {
          out.add(name.substring(1));
        }
      }
      return !out.isEmpty()
          && AtJson.write(without(out, AtJson.parse(expected.substring(4)), 0))
              .equals(AtJson.write(without(out, AtJson.parse(got.substring(4)), 0)));
    }
    if (method.equals("GET") && was.equals("400")) {
      if (is.equals("200") && said.equals("it names no readable field")) {
        // Which fields to give does not matter where no row is given.
        return url.contains("$limit=0") || url.contains("$count");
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
      if (said.startsWith("Mixed inclusion/exclusion $select ")) {
        // Of a request that is wrong in two ways, the other one is told.
        return "UNKNOWN_FIELD".equals(now.get("code"));
      }
      if (said.equals("Query params do not match any primary key or unique index")) {
        // (the same)
        return "ARBAC_CONTROL_NOT_ALLOWED".equals(now.get("code"));
      }
      if (said.startsWith("Cannot bucket ")) {
        // (the same)
        return String.valueOf(now.get("message")).startsWith("Invalid filter value for ");
      }
      return false;
    }
    if (method.equals("GET") && was.equals("403")) {
      // A $with that is too deep as well.
      // Or one that names a relation the user cannot see, as well as one that is refused.
      return said.contains("$with")
          && (String.valueOf(now.get("message")).startsWith("$with nests at most ")
              || "UNKNOWN_RELATION".equals(now.get("code")));
    }
    if (method.equals("PATCH") || method.equals("PUT")) {
      if (method.equals("PATCH") && is.equals("400") && "NOT_FOUND".equals(now.get("code"))) {
        // A patch that does not say which row it is about.
        return String.valueOf(now.get("message")).startsWith("Missing primary key field ");
      }
      if (REFERENCE.equals(code) && code.equals(now.get("code"))) {
        // Of two references to rows out of reach, the other one is named.
        return true;
      }
      if (was.equals("404") || REFERENCE.equals(code)) {
        // A row there is not, or that is or refers to one out of reach, that also lacks a field the user may not set.
        // Or whose related row does not say which one it is.
        String told = String.valueOf(now.get("message"));
        return is.equals("400") && (told.contains("got undefined") || told.contains(" must carry "));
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
      return (was.equals("409")
              || at.contains("$onConflict=ignore")
                  && before.get("insertedCount") instanceof Number stored
                  && stored.intValue() == 0)
          && OUTSIDE.equals(now.get("code"));
    }
    return false;
  }

  /** A value less the fields {@code out} of the rows inside its rows. */
  private static Object without(Set<Object> out, Object value, int depth) {
    if (value instanceof List<?> list) {
      return list.stream().map(one -> without(out, one, depth)).toList();
    }
    if (!(value instanceof Map<?, ?> map)) {
      return value;
    }
    Map<Object, Object> rest = new LinkedHashMap<>();
    map.forEach(
        (name, one) -> {
          if (depth == 0 || !out.contains(name)) {
            rest.put(name, without(out, one, depth + 1));
          }
        });
    return rest;
  }

  private static Set<?> fields(Map<String, Object> meta) {
    return meta.get("fields") instanceof Map<?, ?> fields ? fields.keySet() : Set.of();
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
