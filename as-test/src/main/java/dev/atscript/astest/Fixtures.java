package dev.atscript.astest;

import dev.atscript.AtJson;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.Tables;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Puts the rows of a test in place of those there are. */
@RestController
@RequestMapping("/db/{mount}/fixture/reset")
class Fixtures {
  /** Tables that get {@code {rows: […]}}, or just a list. */
  private static final Map<String, AtType<?>> ONE =
      Map.ofEntries(
          Map.entry("fo-plain", FoPlain.TYPE),
          Map.entry("fo-english", FoEnglish.TYPE),
          Map.entry("fo-russian", FoRussian.TYPE),
          Map.entry("fo-none", FoNone.TYPE),
          Map.entry("fo-all", FoAll.TYPE),
          Map.entry("fo-any", FoAny.TYPE),
          Map.entry("gs-notes", GsNote.TYPE),
          Map.entry("gs-any-notes", GsAnyNote.TYPE),
          Map.entry("gs-default-notes", GsDefaultNote.TYPE),
          Map.entry("gs-ru-notes", GsRuNote.TYPE),
          Map.entry("gs-plain", GsPlain.TYPE),
          Map.entry("sn-docs", SnDoc.TYPE),
          Map.entry("sn-ru", SnRu.TYPE),
          Map.entry("sn-classic", SnClassic.TYPE),
          Map.entry("ns-fallback", NsFallbackItem.TYPE),
          Map.entry("ns-native", NsNativeItem.TYPE),
          Map.entry("ns-codes", NsCode.TYPE),
          Map.entry("np-codes", NpCode.TYPE),
          Map.entry("np-items", NpItem.TYPE),
          Map.entry("np-native-items", NpNativeItem.TYPE),
          Map.entry("np-native-codes", NpNativeCode.TYPE),
          Map.entry("tp-jobs", TpJob.TYPE),
          Map.entry("vx-records", VxRecord.TYPE),
          Map.entry("in-notes", InNote.TYPE),
          Map.entry("ir-notes", IrNote.TYPE),
          Map.entry("ir-notes-plain", IrNote.TYPE),
          Map.entry("ir-pairs", IrPair.TYPE),
          Map.entry("da-ledger", DaLedger.TYPE),
          Map.entry("xd-items", XdItem.TYPE),
          Map.entry("qt-issues", QtIssue.TYPE),
          Map.entry("si-open", SiOpen.TYPE),
          Map.entry("si-dynamic", SiDynamic.TYPE),
          Map.entry("si-sealed", SiSealed.TYPE),
          Map.entry("si-swatches", SiSwatch.TYPE));

  /** As {@link #ONE}, of tables only one database has. */
  static final Map<String, AtType<?>> MORE = new ConcurrentHashMap<>();

  private final Tables tables;

  Fixtures(Database database) {
    this.tables = new Tables(database);
  }

  static AtTable table(AtType<?> type) {
    return AtTable.of(type.node());
  }

  static ResponseEntity<byte[]> json(Object value) {
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .body(AtJson.write(value).getBytes(StandardCharsets.UTF_8));
  }

  static Object parse(byte[] body) {
    return body == null || body.length == 0
        ? null
        : AtJson.parse(new String(body, StandardCharsets.UTF_8));
  }

  @PostMapping
  ResponseEntity<byte[]> reset(
      @PathVariable("mount") String mount, @RequestBody(required = false) byte[] raw) {
    Object body = parse(raw);
    if (body instanceof List<?> rows) {
      replace(rows, ONE.get(mount));
      return json(Map.of("count", rows.size()));
    }
    Map<?, ?> given = body instanceof Map<?, ?> map ? map : Map.of();
    switch (mount) {
      case "at-issues" -> {
        clear(AtIssue.TYPE, AtTicket.TYPE);
        insert(AtTicket.TYPE, given.get("tickets"));
        insert(AtIssue.TYPE, given.get("issues"));
      }
      case "resolve-issues" -> {
        clear(RqLink.TYPE, ResolveIssue.TYPE, RqTicket.TYPE);
        insert(RqTicket.TYPE, given.get("tickets"));
        insert(ResolveIssue.TYPE, given.get("issues"));
      }
      case "rr-tickets" -> {
        clear(RrTicket.TYPE, RrNote.TYPE, RrAlias.TYPE);
        insert(RrTicket.TYPE, given.get("tickets"));
        insert(RrNote.TYPE, given.get("notes"));
        insert(RrAlias.TYPE, given.get("aliases"));
      }
      case "mr-owners" -> {
        clear(MrItem.TYPE, MrDoc.TYPE, MrOwner.TYPE);
        insert(MrOwner.TYPE, given.get("owners"));
        insert(MrItem.TYPE, given.get("items"));
        insert(MrDoc.TYPE, given.get("docs"));
      }
      case "wv-owners" -> {
        clear(WvTicket.TYPE, WvOwner.TYPE);
        insert(WvOwner.TYPE, given.get("owners"));
        insert(WvTicket.TYPE, given.get("tickets"));
        return json(Map.of("ids", ids(WvTicket.TYPE, "code")));
      }
      case "lg-parents" -> {
        clear(LgItem.TYPE, LgParent.TYPE);
        insert(LgParent.TYPE, given.get("parents"));
        insert(LgItem.TYPE, given.get("items"));
        return json(Map.of("ids", ids(LgItem.TYPE, "label")));
      }
      case "lw-docs" -> {
        clear(LwDoc.TYPE, LwOwner.TYPE);
        insert(
            LwOwner.TYPE, List.of(Map.of("id", 1, "name", "Ann"), Map.of("id", 2, "name", "Ben")));
        insert(LwDoc.TYPE, given.get("rows"));
      }
      case "mc-items" -> {
        clear(McItem.TYPE, McMaker.TYPE);
        insert(
            McMaker.TYPE, List.of(Map.of("id", 1, "name", "One"), Map.of("id", 2, "name", "Two")));
        insert(McItem.TYPE, given.get("rows"));
      }
      case "ts-readings" -> {
        clear(TsReading.TYPE, TsArchive.TYPE, TsMark.TYPE, TsSensor.TYPE);
        insert(TsSensor.TYPE, given.get("sensors"));
        insert(TsReading.TYPE, given.get("readings"));
        insert(TsMark.TYPE, List.of(Map.of("id", 1, "at", 1, "sensorId", 1)));
      }
      default -> {
        AtType<?> type = ONE.getOrDefault(mount, MORE.get(mount));
        if (type == null) {
          throw Request.refusal(400, "No fixture for " + mount);
        }
        replace(given.get("rows"), type);
      }
    }
    return json(Map.of("ok", true));
  }

  private void clear(AtType<?>... types) {
    for (AtType<?> type : types) {
      tables.delete(table(type), Map.of());
    }
  }

  private void insert(AtType<?> type, Object rows) {
    tables.insertAll(table(type), rows);
  }

  private void replace(Object rows, AtType<?> type) {
    clear(type);
    insert(type, rows);
  }

  private Map<String, Object> ids(AtType<?> type, String by) {
    Map<String, Object> out = new LinkedHashMap<>();
    tables.all(table(type)).forEach(row -> out.put((String) row.get(by), row.get("id")));
    return out;
  }
}
