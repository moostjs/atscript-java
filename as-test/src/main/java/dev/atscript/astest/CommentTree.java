package dev.atscript.astest;

import dev.atscript.AtType;
import dev.atscript.astest.models.CtComment;
import dev.atscript.astest.models.CtPost;
import dev.atscript.astest.models.CtReaction;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.db.Tables;
import dev.atscript.spring.AtTableController;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A post with comments that answer each other: a tree in one table, whose rows have rows too. */
@RestController
@RequestMapping("/db/ct-posts")
class CommentTree extends AtTableController<CtPost> {
  private final Rows<CtPost> posts;
  private final Rows<CtComment> comments;
  private final Rows<CtReaction> reactions;
  private final Tables tables;

  CommentTree(Database database) {
    super(CtPost.TYPE, database);
    this.posts = Rows.of(CtPost.TYPE, database);
    this.comments = Rows.of(CtComment.TYPE, database);
    this.reactions = Rows.of(CtReaction.TYPE, database);
    this.tables = new Tables(database);
  }

  @PostMapping("/fixture/reset")
  Map<String, Object> reset() {
    reactions.removeMany(Map.of());
    comments.removeMany(Map.of());
    posts.removeMany(Map.of());
    posts.insert(Map.of("id", 1));
    comments.insert(Map.of("id", 1, "postId", 1));
    comments.insert(Map.of("id", 2, "postId", 1, "parentId", 1));
    reactions.insert(Map.of("id", 1, "commentId", 2));
    return Map.of("ok", true);
  }

  @PostMapping("/fixture/delete-comments")
  Map<String, Object> deleteComments(@RequestBody Map<String, Object> body) {
    comments.removeMany(Map.of("postId", body.get("postId")));
    return Map.of("ok", true);
  }

  @GetMapping("/fixture/state")
  ResponseEntity<byte[]> state() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("posts", tables.all(Fixtures.table(CtPost.TYPE)).stream().map(row -> row.get("id")).toList());
    out.put("comments", all(CtComment.TYPE, "id", "parentId"));
    out.put("reactions", all(CtReaction.TYPE, "id", "commentId"));
    return Fixtures.json(out);
  }

  private List<List<Object>> all(AtType<?> type, String... fields) {
    return tables.all(Fixtures.table(type)).stream()
        .sorted(Comparator.comparing(row -> String.valueOf(row.get("id"))))
        .map(row -> Arrays.stream(fields).<Object>map(row::get).toList())
        .toList();
  }
}
